package com.example.problem.ai;

import com.example.clients.judge.SandboxSlots;
import com.example.common.aigen.InputSpec;
import com.example.common.properties.JudgeProperties;
import com.example.judge.api.SandboxExecutionService;
import com.example.judge.api.SandboxExecutionService.*;
import com.example.pojo.enums.Language;
import com.example.problem.ai.AiProblemGenerationAgentClient.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProblemGeneratorCollisionTests {
    private final InputSpec spec = new InputSpec(List.of(
            new InputSpec.LineRule("1", List.of(new InputSpec.TokenRule("INT",1L,4L,"n",null))),
            new InputSpec.LineRule("1", List.of(new InputSpec.TokenRule("INT",1L,4L,null,"n")))),
            5, 1000, List.of(), 2);
    private final ExecutionAttempt attempt = ExecutionAttempt.verification("problem-generator-collision");
    private final SandboxExecutionService sandbox = mock(SandboxExecutionService.class);
    private final List<Integer> sizes = new ArrayList<>();

    private ProblemGenerator.Result generate(List<Integer> plan, List<String> samples, boolean unstable) {
        var program = new CompiledProgram(Language.CPP17,new byte[]{1},"/work");
        when(sandbox.compile(attempt, Language.CPP17,"fixture")).thenReturn(new Compilation(true,program,"",""));
        when(sandbox.run(eq(attempt),eq(program),anyString(),eq(3000L),eq(256L))).thenAnswer(call -> {
            String[] args = call.<String>getArgument(2).trim().split(" ");
            int n = Integer.parseInt(args[3]);
            sizes.add(n);
            String value = unstable && n == 2 && Collections.frequency(sizes, 2) == 2 ? "2" : "1";
            return new RunResult(false,false,false,0,0,1,1,n+"\n"+(value+" ").repeat(n).trim()+"\n",
                    "",true,1,1,1,1,0,"test");
        });
        return ProblemGenerator.generateChecked(sandbox,new SandboxSlots(new JudgeProperties()),attempt,
                new GeneratorPlan("CPP17","fixture",plan.stream().map(n -> new GeneratorCase("BOUNDARY",n,"edge")).toList()),
                spec,42L,samples,()->{},()->{});
    }

    @Test void duplicateMinimumMovesOnlySecondCaseAndReplaysReplacement() {
        var generated = generate(List.of(1,1,4), List.of(), false);
        assertTrue(generated.rescaled());
        var values = generated.inputs();
        assertEquals(List.of("1\n1\n","2\n1 1\n","4\n1 1 1 1\n"), values);
        assertEquals(3,new HashSet<>(values).size());
        assertEquals(2,Collections.frequency(sizes,2));
    }

    @Test void normalDescriptorSizesArePassedAsSupplied() {
        assertFalse(generate(List.of(1,2,4),List.of(),false).rescaled());
        assertEquals(List.of(1,1,2,2,4,4),sizes);
    }

    @Test void replacementCannotBypassStabilityGate() {
        var error = assertThrows(ProblemGenerator.Rejected.class, () -> generate(List.of(1,1,4),List.of(),true));
        assertEquals("GENERATOR_UNSTABLE",error.getMessage());
    }

    @Test void sampleCollisionCannotEraseTheOnlyMinimum() {
        var error = assertThrows(ProblemGenerator.Rejected.class, () -> generate(List.of(1,4),List.of("1\n1  \n"),false));
        assertEquals("GENERATOR_DUPLICATE",error.getMessage());
    }
}
