package com.example.clients.problem;

import com.example.common.exception.BusinessException;
import com.example.common.http.LimitedHttpBodySubscriber;
import com.example.common.http.ServiceHeaders;
import com.example.common.problem.ProblemEvaluationDirectory;
import com.example.common.properties.ProblemServiceProperties;
import com.example.pojo.vo.ProblemEvaluationDataVO;
import com.example.pojo.vo.ProblemEvaluationVO;
import com.example.pojo.vo.ProblemFactsVO;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** Authenticated problem-owned facts, including large fixed test sets; never queries local tables. */
@Service
@Primary
@ConditionalOnProperty(name = "problem-service.http-enabled", havingValue = "true")
public class RemoteProblemEvaluationDirectory implements ProblemEvaluationDirectory {
    private final ProblemServiceProperties properties;
    private final ObjectMapper mapper;
    private final LoadBalancerClient loadBalancer;
    private final HttpClient client;

    public RemoteProblemEvaluationDirectory(ProblemServiceProperties properties, ObjectMapper mapper,
                                           LoadBalancerClient loadBalancer) {
        org.springframework.util.Assert.isTrue(properties.getTimeoutMs() >= 100 && properties.getTimeoutMs() <= 300000,
                "Problem facts timeout must be between 100 and 300000 ms");
        org.springframework.util.Assert.isTrue(properties.getMaxMessageBytes() >= 1024 && properties.getMaxMessageBytes() <= 256 * 1024 * 1024,
                "Problem facts byte limit must be between 1 KiB and 256 MiB");
        this.properties = properties;
        this.mapper = mapper;
        this.loadBalancer = loadBalancer;
        client = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(properties.getTimeoutMs()))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @Override
    public ProblemFactsVO getFacts(String problemKey) {
        key(problemKey);
        var facts = exchange("/internal/v1/problems/" + problemKey + "/facts", false, ProblemFactsVO.class);
        validate(facts);
        if (!problemKey.equals(facts.problemKey())) throw unavailable();
        return facts;
    }

    @Override
    public ProblemEvaluationVO capture(String problemKey) {
        key(problemKey);
        var result = exchange("/internal/v1/problems/" + problemKey + "/evaluations", true, ProblemEvaluationVO.class);
        validate(result);
        if (!problemKey.equals(result.data().problem().problemKey())) throw unavailable();
        return result;
    }

    @Override
    public ProblemFactsVO getFactsById(Long problemId) {
        if (problemId==null || problemId<=0) throw new BusinessException(404,"PROBLEM_NOT_FOUND");
        var facts=exchange("/internal/v1/problems/ids/"+problemId+"/facts",false,ProblemFactsVO.class);
        validate(facts);
        if (!problemId.equals(facts.problemId())) throw unavailable();
        return facts;
    }

    @Override
    public ProblemEvaluationVO getEvaluation(String evaluationVersion) {
        if (evaluationVersion == null || !evaluationVersion.matches("[a-f0-9]{64}")) throw unavailable();
        var result = exchange("/internal/v1/problems/evaluations/" + evaluationVersion, false, ProblemEvaluationVO.class);
        validate(result);
        if (!evaluationVersion.equals(result.evaluationVersion())) throw unavailable();
        return result;
    }

    private void key(String problemKey) {
        if (problemKey == null || problemKey.length() > 64 || !problemKey.matches("[a-z0-9]+(?:-[a-z0-9]+)*")) {
            throw new BusinessException(404, "PROBLEM_NOT_FOUND");
        }
    }

    private void validate(ProblemFactsVO facts) {
        if (facts == null || facts.problemId() == null || facts.problemId() <= 0 || facts.problemKey() == null
                || facts.publicationStatus() == null || !Set.of("PUBLISHED", "DRAFT").contains(facts.publicationStatus())
                || facts.supportedLanguages() == null || facts.supportedLanguages().isEmpty()
                || facts.supportedLanguages().stream().anyMatch(java.util.Objects::isNull)) throw unavailable();
    }

    private void validate(ProblemEvaluationVO result) {
        if (result == null || result.evaluationVersion() == null || !result.evaluationVersion().matches("[a-f0-9]{64}")
                || result.createdAt() == null || result.data() == null) throw unavailable();
        var data = result.data();
        validate(data.problem());
        if (data.schemaVersion() != 1 || data.timeLimitMs() <= 0 || data.memoryLimitMb() <= 0
                || !ProblemEvaluationDataVO.COMPARISON_POLICY.equals(data.comparisonPolicy())
                || data.cases() == null || data.referenceSolutions() == null) throw unavailable();
        Set<Integer> indexes = new HashSet<>();
        for (var item : data.cases()) {
            if (item == null || item.caseIndex() < 1 || !indexes.add(item.caseIndex())
                    || item.inputData() == null || item.expectedOutput() == null) throw unavailable();
        }
        try {
            String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(mapper.writeValueAsString(data).getBytes(StandardCharsets.UTF_8)));
            if (!hash.equals(result.evaluationVersion())) throw unavailable();
        } catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }

    private <T> T exchange(String path, boolean post, Class<T> type) {
        try {
            var builder = HttpRequest.newBuilder(origin().resolve(path)).timeout(Duration.ofMillis(properties.getTimeoutMs()))
                    .header(ServiceHeaders.INTERNAL_CALLER, properties.getCallerId())
                    .header(ServiceHeaders.INTERNAL_TOKEN, properties.getToken())
                    .header(ServiceHeaders.REQUEST_ID, ServiceHeaders.currentRequestId()).header("Accept", "application/json");
            var request = (post ? builder.POST(HttpRequest.BodyPublishers.noBody()) : builder.GET()).build();
            var future = client.sendAsync(request, info -> new LimitedHttpBodySubscriber(properties.getMaxMessageBytes()));
            try {
                var response = future.get(properties.getTimeoutMs(), TimeUnit.MILLISECONDS);
                if (!MediaType.parseMediaType(response.headers().firstValue("Content-Type").orElse(""))
                        .isCompatibleWith(MediaType.APPLICATION_JSON)) throw unavailable();
                var body = mapper.readTree(response.body());
                int status = response.statusCode();
                if (body == null || !body.path("code").isInt() || body.path("code").asInt() != status) throw unavailable();
                if (status == 404 && Set.of("PROBLEM_NOT_FOUND", "EVALUATION_NOT_FOUND").contains(body.path("message").asText())) {
                    throw new BusinessException(404, body.path("message").asText());
                }
                if (status != 200 || !body.hasNonNull("data")) throw unavailable();
                return mapper.readerFor(type).with(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
                        .with(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES).readValue(body.get("data"));
            } finally { if (!future.isDone()) future.cancel(true); }
        } catch (BusinessException ex) { throw ex;
        } catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw unavailable();
        } catch (Exception ex) { throw unavailable(); }
    }

    private URI origin() {
        URI uri;
        if (properties.isDiscoveryEnabled()) {
            var instance = loadBalancer.choose(properties.getServiceId());
            if (instance == null) throw unavailable();
            uri = instance.getUri();
        } else uri = URI.create(properties.getBaseUrl());
        if (properties.getToken() == null || properties.getToken().isBlank()
                || !("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))
                || uri.getHost() == null || uri.getUserInfo() != null || uri.getRawQuery() != null
                || uri.getFragment() != null || !(uri.getPath().isEmpty() || "/".equals(uri.getPath()))) throw unavailable();
        return uri;
    }

    private BusinessException unavailable() { return new BusinessException(503, "PROBLEM_FACTS_UNAVAILABLE"); }
}
