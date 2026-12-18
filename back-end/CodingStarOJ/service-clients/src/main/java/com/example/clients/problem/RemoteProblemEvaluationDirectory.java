package com.example.clients.problem;

import com.example.common.exception.BusinessException;
import com.example.common.problem.ProblemEvaluationDirectory;
import com.example.common.properties.ProblemServiceProperties;
import com.example.pojo.vo.ProblemEvaluationDataVO;
import com.example.pojo.vo.ProblemEvaluationVO;
import com.example.pojo.vo.ProblemFactsVO;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;

/** Authenticated problem-owned facts, including large fixed test sets; never queries local tables. */
@Service
@Primary
@ConditionalOnProperty(name = "problem-service.http-enabled", havingValue = "true")
public class RemoteProblemEvaluationDirectory implements ProblemEvaluationDirectory {
    private final ObjectMapper mapper;
    private final ProblemHttpTransport transport;

    public RemoteProblemEvaluationDirectory(ProblemServiceProperties properties, ObjectMapper mapper,
                                           LoadBalancerClient loadBalancer) {
        this.mapper = mapper;
        transport = new ProblemHttpTransport(properties, mapper, loadBalancer);
    }

    @Override
    public ProblemFactsVO getFacts(String problemKey) {
        key(problemKey);
        var facts = exchange("/internal/v1/problems/" + problemKey + "/facts", false, ProblemFactsVO.class);
        validateFacts(facts);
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
        validateFacts(facts);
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
        if (problemKey == null || problemKey.length() > 64 || !problemKey.matches("(?:P[0-9]{5}|[a-z0-9]+(?:-[a-z0-9]+)*)")) {
            throw new BusinessException(404, "PROBLEM_NOT_FOUND");
        }
    }

    static void validateFacts(ProblemFactsVO facts) {
        if (facts == null || facts.problemId() == null || facts.problemId() <= 0 || facts.problemKey() == null
                || facts.publicationStatus() == null || !Set.of("PUBLISHED", "DRAFT").contains(facts.publicationStatus())
                || facts.supportedLanguages() == null || facts.supportedLanguages().isEmpty()
                || facts.supportedLanguages().stream().anyMatch(java.util.Objects::isNull)) throw unavailable();
    }

    private void validate(ProblemEvaluationVO result) {
        if (result == null || result.evaluationVersion() == null || !result.evaluationVersion().matches("[a-f0-9]{64}")
                || result.createdAt() == null || result.data() == null) throw unavailable();
        var data = result.data();
        validateFacts(data.problem());
        if (!data.supportsLimitPolicy() || data.timeLimitMs() <= 0 || data.memoryLimitMb() <= 0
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
        return transport.exchange(path, post, null, type);
    }

    private static BusinessException unavailable() { return ProblemHttpTransport.unavailable(); }
}
