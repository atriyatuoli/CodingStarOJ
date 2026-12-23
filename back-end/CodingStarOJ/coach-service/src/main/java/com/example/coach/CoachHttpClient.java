package com.example.coach;

import com.example.common.exception.BusinessException;
import com.example.common.http.LimitedHttpBodySubscriber;
import com.example.common.http.ServiceHeaders;
import lombok.RequiredArgsConstructor;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Component
@RequiredArgsConstructor
class CoachHttpClient implements CoachRemote {
    private final CoachSettings settings;
    private final ObjectMapper mapper;
    private final LoadBalancerClient discovery;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    @Override
    public java.util.List<Student> students(java.util.List<String> names) {
        var result = domain("oj-user",settings.getUserUrl(),"/internal/coach/users/students", Map.of("usernames",names));
        return java.util.List.of(mapper.treeToValue(result.path("students"),Student[].class));
    }

    @Override
    public java.util.List<Long> problems(java.util.List<Long> ids) {
        var result = domain("oj-problem",settings.getProblemUrl(),"/internal/coach/problems/assignment-targets", Map.of("problemIds",ids));
        return java.util.List.of(mapper.treeToValue(result.path("problemIds"),Long[].class));
    }

    @Override
    public Topic topic(String key) {
        var data = domain("oj-problem", settings.getProblemUrl(), "/internal/coach/problems/topic?problemKey="
                + java.net.URLEncoder.encode(key, java.nio.charset.StandardCharsets.UTF_8), null);
        return mapper.treeToValue(data, Topic.class);
    }

    @Override
    public Submission submission(long id,long user) {
        var data = domain("oj-submission",settings.getSubmissionUrl(),"/internal/coach/submissions/"+id+"?userId="+user,null);
        return mapper.treeToValue(data,Submission.class);
    }

    @Override
    public Statement statement(long problem,long user) {
        var data = domain("oj-problem",settings.getProblemUrl(),"/internal/coach/problems/"+problem+"?userId="+user,null);
        return new Statement(data.path("statement").asString(null), data.path("distanceVersion").asString(null));
    }

    @Override
    public Verify verify(String taskId,long problem,long submission,long user,String input) {
        var data = domain("oj-problem",settings.getProblemUrl(),"/internal/coach/problems/"+problem+"/verify",
                Map.of("taskId",taskId,"submissionId",submission,"userId",user,"input",input));
        if (!data.path("verified").isBoolean()) throw unavailable();
        return mapper.treeToValue(data,Verify.class);
    }

    private JsonNode domain(String service,String base,String path,Object payload) {
        if (settings.getToken() == null || settings.getToken().isBlank()) throw unavailable();
        var request = HttpRequest.newBuilder(origin(service,base,settings.isDiscoveryEnabled()).resolve(path))
                .header(ServiceHeaders.INTERNAL_CALLER,"oj-coach").header(ServiceHeaders.INTERNAL_TOKEN,settings.getToken());
        var response = exchange(request,payload,payload == null ? 5 : 120,Map.of());
        if (response.path("code").asInt(0)==429) throw new BusinessException(429,"COACH_BUSY");
        if (!response.path("code").isInt() || response.path("code").asInt() != 200 || !response.path("data").isObject())
            throw unavailable();
        return response.get("data");
    }

    @Override
    public Submission reference(long id, long user) {
        return mapper.treeToValue(domain("oj-submission", settings.getSubmissionUrl(),
                "/internal/coach/submissions/" + id + "?userId=" + user + "&reference=true", null), Submission.class);
    }

    @Override
    public Answer chat(String taskId, ChatRequest payload) {
        return mapper.treeToValue(invoke("/v1/coach/chat", taskId, payload), Answer.class);
    }

    @Override
    public Reply step(String taskId,Step payload) {
        return mapper.treeToValue(invoke("/v1/coach/step", taskId, payload), Reply.class);
    }

    private JsonNode invoke(String path, String taskId, Object payload) {
        if (settings.getAgentToken() == null || settings.getAgentToken().isBlank()) throw unavailable();
        var request = HttpRequest.newBuilder(origin(settings.getAgentServiceId(),settings.getAgentUrl(),settings.isAgentDiscoveryEnabled())
                .resolve(path)).header("X-Agent-Token",settings.getAgentToken());
        // The Agent ledger deduplicates by request UUID, including after an unknown transport outcome.
        String requestKey = (path.endsWith("/chat") ? "coach-chat:" : "coach-step:") + taskId;
        var headers = Map.of("X-AI-Protocol","1","X-AI-Task","coach_"+taskId,"X-AI-Attempt","1",
                "X-AI-Request",UUID.nameUUIDFromBytes(requestKey.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString(),
                "X-AI-Deadline-Ms", Long.toString(System.currentTimeMillis()+60000));
        headers.forEach(request::header);
        return exchange(request,payload,60,headers);
    }

    private JsonNode exchange(HttpRequest.Builder builder,Object payload,int seconds,Map<String,String> correlation) {
        builder.timeout(Duration.ofSeconds(seconds)).header(ServiceHeaders.REQUEST_ID,ServiceHeaders.currentRequestId())
                .header("Accept","application/json");
        if (payload != null) builder.header("Content-Type","application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(payload)));
        var response = client.sendAsync(builder.build(), info -> new LimitedHttpBodySubscriber(1024*1024));
        try {
            var result = response.get(seconds,TimeUnit.SECONDS);
            if (result.statusCode()==429 || result.statusCode()==504)
                throw new BusinessException(result.statusCode(),"COACH_UNAVAILABLE");
            if (!correlation.isEmpty() && result.statusCode()==502) {
                var error = mapper.readTree(result.body()).path("error").asString("");
                throw new BusinessException("COACH_BUDGET".equals(error) ? 402 : 502,"COACH_REJECTED");
            }
            if (result.statusCode()==403 || result.statusCode()==404) throw new BusinessException(403,"当前提交无法使用教练");
            if (result.statusCode()!=200 || !MediaType.parseMediaType(result.headers().firstValue("Content-Type").orElse(""))
                    .isCompatibleWith(MediaType.APPLICATION_JSON)
                    || correlation.entrySet().stream().anyMatch(h -> !result.headers().allValues(h.getKey()).equals(java.util.List.of(h.getValue()))))
                throw unavailable();
            return mapper.readTree(result.body());
        } catch (BusinessException rejected) {
            throw rejected;
        } catch (java.util.concurrent.TimeoutException timeout) {
            throw new BusinessException(504,"COACH_TIMEOUT");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (Exception invalidResponse) {
            throw unavailable();
        } finally {
            if (!response.isDone()) response.cancel(true);
        }
    }

    private URI origin(String service,String url,boolean useDiscovery) {
        URI endpoint;
        if (useDiscovery) {
            var instance = discovery.choose(service);
            if (instance == null) throw unavailable();
            endpoint = instance.getUri();
        } else endpoint = URI.create(url);
        if (!java.util.Set.of("https","http").contains(endpoint.getScheme()) || endpoint.getHost() == null
                || endpoint.getUserInfo()!=null || endpoint.getQuery()!=null || endpoint.getFragment()!=null
                || !(endpoint.getPath().isEmpty() || "/".equals(endpoint.getPath()))) throw unavailable();
        return endpoint;
    }

    private static BusinessException unavailable() { return new BusinessException(503,"教练暂时无法核验或处理请求"); }
}
