package com.example.problem.ai;

import com.example.clients.judge.*;
import com.example.common.aigen.InputSpec;
import com.example.common.judge.CaseFiles;
import com.example.common.properties.*;
import com.example.judge.api.SandboxExecutionService.ExecutionAttempt;
import com.example.pojo.enums.Language;
import com.example.problem.ai.AiProblemGenerationAgentClient.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="CODINGSTAR_LIVE_JUDGE_TEST", matches="true")
class ProblemGeneratorLiveTests {
    final JudgeServiceClient client;
    final SandboxSlots slots = new SandboxSlots(new JudgeProperties());
    final ExecutionAttempt attempt = ExecutionAttempt.verification("problem-generator-integration");
    final InputSpec spec = new InputSpec(List.of(
            new InputSpec.LineRule("1", List.of(new InputSpec.TokenRule("INT",1L,200000L,"n",null))),
            new InputSpec.LineRule("1", List.of(new InputSpec.TokenRule("INT",1L,1000000000L,null,"n")))),
            200001, 4000000, List.of(), 2);
    final List<GeneratorCase> cases = List.of(1,2,3,4,5,6,7,8,9,200000).stream()
            .map(n -> new GeneratorCase(n == 1 ? "MINIMUM" : n == 200000 ? "MAXIMUM" : "STRUCTURE", n, "peak")).toList();

    ProblemGeneratorLiveTests() {
        var props = new JudgeServiceProperties();
        props.setToken(System.getenv("JUDGE_SERVICE_TOKEN"));
        props.setBaseUrl(System.getenv().getOrDefault("CODINGSTAR_TEST_JUDGE_URL","http://127.0.0.1:8081"));
        client = new JudgeServiceClient(props, new ObjectMapper());
    }

    List<String> generate(String source) {
        return ProblemGenerator.generate(client, slots, attempt, new GeneratorPlan("CPP17",source,cases),
                spec, 42L, List.of("1\n2\n"), () -> {});
    }

    @Test void deterministicPeakAndValidator() {
        var results = generate("""
                #include <iostream>
                int main(){
                  long long seed; int i,t,n; std::cin>>seed>>i>>t>>n;
                  std::cout<<n<<'\\n';
                  for(int j=0;j<n;j++) std::cout<<100000000+seed+i+(j<(n+1)/2?2*j:2*(n-j)-1)<<(j+1==n?'\\n':' ');
                }
                """);
        assertEquals(10, results.stream().distinct().count());
        assertEquals(2000007, CaseFiles.bytes(results.getLast()));
        String large = CaseFiles.read(results.getLast());
        assertTrue(large.startsWith("200000\n100000052 100000054 "));
        var validator = client.compile(attempt, Language.CPP17, """
                #include <iostream>
                int main(){int n,x; if(!(std::cin>>n))return 1;
                  for(int j=0;j<n;j++)if(!(std::cin>>x)||x!=100000052+(j<(n+1)/2?2*j:2*(n-j)-1))return 1;
                  return (std::cin>>x)?1:0;}
                """);
        assertTrue(validator.success());
        assertEquals(0, client.run(attempt, validator.program(), large, 3000,256).exitCode());
        assertEquals(1, client.run(attempt, validator.program(), "1\n2\n", 3000,256).exitCode());
    }

    @Test void rejectsFailures() {
        reject("COMPILE", "invalid syntax");
        reject("INVALID", "std::cout<<\"1\\n0\\n\";");
        reject("DUPLICATE", "std::cout<<\"1\\n2  \\n\";");
        reject("TIMEOUT", "for(;;){}");
        reject("OUTPUT", "std::cout<<std::string(17000000,'x');");
    }

    void reject(String reason, String body) {
        var error = assertThrows(ProblemGenerator.Rejected.class,
                () -> generate("#include <iostream>\nint main(){"+body+"}"));
        assertEquals("GENERATOR_"+reason,error.getMessage());
    }
}
