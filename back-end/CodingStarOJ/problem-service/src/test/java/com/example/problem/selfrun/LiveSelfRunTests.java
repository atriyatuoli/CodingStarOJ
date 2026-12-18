package com.example.problem.selfrun;

import com.example.clients.judge.JudgeServiceClient;
import com.example.clients.judge.SandboxSlots;
import com.example.common.properties.JudgeProperties;
import com.example.common.properties.JudgeServiceProperties;
import com.example.common.web.auth.CurrentUser;
import com.example.common.web.auth.CurrentUserAccess;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.enums.Language;
import com.example.pojo.enums.UserRole;
import com.example.problem.service.ContestVisibilityService;
import com.example.problem.service.ProblemService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.Executors;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** Real Redis and sandbox, with a fixture user and library problem at the HTTP boundary. */
@EnabledIfEnvironmentVariable(named = "OJ_LIVE_SELF_RUN", matches = "true")
class LiveSelfRunTests {
    @Test
    void runsLibrarySampleInEveryLanguageThroughThePublicApi() throws Exception {
        var config = new RedisStandaloneConfiguration(System.getenv("OJ_SELF_RUN_TEST_REDIS_HOST"),
                Integer.parseInt(System.getenv("OJ_SELF_RUN_TEST_REDIS_PORT")));
        config.setPassword(System.getenv().getOrDefault("OJ_SELF_RUN_TEST_REDIS_PASSWORD", ""));
        var connections = new LettuceConnectionFactory(config);
        connections.afterPropertiesSet();
        try (var executor = Executors.newSingleThreadExecutor()) {
            var json = JsonMapper.builderWithJackson2Defaults().build();
            var store = new SelfRunStore(new StringRedisTemplate(connections), json, "test-" + UUID.randomUUID(),
                    Duration.ofMinutes(3), Duration.ofMinutes(4));
            var judge = new JudgeServiceProperties();
            judge.setBaseUrl(System.getenv().getOrDefault("JUDGE_SERVICE_BASE_URL", judge.getBaseUrl()));
            judge.setToken(System.getenv("JUDGE_SERVICE_TOKEN"));
            var limits = new JudgeProperties();
            var worker = new SelfRunWorker(new SandboxSlots(limits), new JudgeServiceClient(judge, json));
            var identity = mock(CurrentUserAccess.class);
            when(identity.requireCurrentUser()).thenReturn(new CurrentUser(1L, "student", "Student", UserRole.STUDENT));
            var problem = new ProblemEntity();
            problem.setId(1L);
            problem.setProblemKey("P00001");
            problem.setTimeLimitMs(1000L);
            problem.setMemoryLimitMb(256L);
            var catalog = mock(ProblemService.class);
            when(catalog.getProblemEntity("P00001")).thenReturn(problem);
            when(catalog.isPublished(problem)).thenReturn(true);
            when(catalog.hasActiveReferenceSolution(1L)).thenReturn(true);
            when(catalog.supports(eq(problem), any(Language.class))).thenReturn(true);
            var service = new SelfRunService(identity, catalog, mock(ContestVisibilityService.class), store,
                    worker, executor, limits, judge);
            var http = MockMvcBuilders.standaloneSetup(new SelfRunController(service)).build();
            String endpoint = "/api/problems/P00001/self-runs";
            for (var language : Language.values()) {
                String source = switch (language) {
                    case JAVA21 -> "import java.util.*; class Main {public static void main(String[] a) {Scanner s=new Scanner(System.in);System.out.println(s.nextInt()+s.nextInt());}}";
                    case CPP17 -> "#include <iostream>\nint main(){int a,b; std::cin>>a>>b;std::cout<<a+b<<'\\n';}";
                    case PYTHON3 -> "print(sum(map(int, input().split())))";
                    case C17 -> "#include <stdio.h>\nint main(void){int a,b; if(scanf(\"%d%d\",&a,&b)!=2)return 1; printf(\"%d\\n\",a+b); return 0;}";
                };
                var request = new SelfRunController.Request(language, source, "1 2\n", UUID.randomUUID().toString());
                var response = http.perform(post(endpoint).contentType("application/json")
                        .content(json.writeValueAsBytes(request))).andReturn().getResponse();
                var runId = json.readTree(response.getContentAsByteArray()).at("/data/runId").asString();
                assertThat(runId).isNotBlank();
                org.awaitility.Awaitility.await().atMost(Duration.ofMinutes(2)).until(() -> {
                    var result = http.perform(get(endpoint + "/" + runId)).andReturn().getResponse();
                    var data = json.readTree(result.getContentAsByteArray()).get("data");
                    var state = data.get("status").asString();
                    if ("RUNNING".equals(state) || "QUEUED".equals(state)) return false;
                    assertThat(state).as("%s: %s", language, data).isEqualTo("SUCCEEDED");
                    assertThat(data.get("stdout").asString()).isEqualTo("3\n");
                    return true;
                });
            }
        } finally {
            connections.destroy();
        }
    }
}
