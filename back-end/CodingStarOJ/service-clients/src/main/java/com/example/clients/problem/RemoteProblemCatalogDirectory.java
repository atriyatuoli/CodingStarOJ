package com.example.clients.problem;

import com.example.common.exception.BusinessException;
import com.example.common.problem.ProblemCatalogDirectory;
import com.example.common.properties.ProblemServiceProperties;
import com.example.pojo.dto.ProblemPageViewerDTO;
import com.example.pojo.dto.ProblemVisibilityDTO;
import com.example.pojo.vo.ProblemCatalogEntryVO;
import com.example.pojo.vo.ProblemDetailVO;
import com.example.pojo.vo.ProblemReadinessVO;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.util.Collection;
import java.util.List;
import java.util.Objects;

@Service
@Primary
@ConditionalOnProperty(name = "problem-service.catalog-http-enabled", havingValue = "true")
public class RemoteProblemCatalogDirectory implements ProblemCatalogDirectory {
    private final ProblemHttpTransport transport;

    public RemoteProblemCatalogDirectory(ProblemServiceProperties properties, ObjectMapper mapper, LoadBalancerClient loadBalancer) {
        transport = new ProblemHttpTransport(properties, mapper, loadBalancer);
    }

    @Override
    public ProblemReadinessVO readiness(String problemKey) {
        key(problemKey);
        var result = read("/internal/v1/problems/" + problemKey + "/readiness");
        if (!problemKey.equals(result.facts().problemKey())) throw ProblemHttpTransport.unavailable();
        return result;
    }

    @Override
    public ProblemReadinessVO readinessById(Long problemId) {
        if (problemId == null || problemId <= 0) throw new BusinessException(404, "PROBLEM_NOT_FOUND");
        var result = read("/internal/v1/problems/ids/" + problemId + "/readiness");
        if (!problemId.equals(result.facts().problemId())) throw ProblemHttpTransport.unavailable();
        return result;
    }

    private ProblemReadinessVO read(String path) {
        var result = transport.exchange(path, false, null, ProblemReadinessVO.class);
        RemoteProblemEvaluationDirectory.validateFacts(result.facts());
        return result;
    }

    @Override
    public ProblemReadinessVO checkForPublication(Long problemId) {
        // A read-only HTTP response cannot hold the problem owner's lock across a contest commit.
        // Fail closed until the durable publication/reservation protocol is introduced.
        throw new BusinessException(503, "CONTEST_COORDINATION_REQUIRED");
    }

    @Override
    public List<ProblemCatalogEntryVO> summaries(Collection<Long> problemIds) {
        if (problemIds == null || problemIds.size() > BATCH_SIZE
                || problemIds.stream().anyMatch(id -> id == null || id <= 0)) throw new BusinessException(400, "INVALID_PROBLEM_IDS");
        if (problemIds.isEmpty()) return List.of();
        var result = transport.exchange("/internal/v1/problem-catalog/summaries", true,
                new ProblemVisibilityDTO(List.copyOf(problemIds)), ProblemCatalogEntryVO[].class);
        if (result.length > problemIds.size() || java.util.Arrays.stream(result).anyMatch(row -> row == null
                || !problemIds.contains(row.problemId()) || row.problemKey() == null || row.title() == null)
                || java.util.Arrays.stream(result).map(ProblemCatalogEntryVO::problemId).distinct().count() != result.length) {
            throw ProblemHttpTransport.unavailable();
        }
        return List.of(result);
    }

    @Override
    public ProblemDetailVO contestPage(String problemKey, ProblemPageViewerDTO viewer) {
        key(problemKey);
        if (viewer == null || viewer.userId() == null || viewer.userId() <= 0) throw new BusinessException(400, "INVALID_PROBLEM_VIEWER");
        var result = transport.exchange("/internal/v1/problem-catalog/" + problemKey + "/page", true, viewer, ProblemDetailVO.class);
        if (!Objects.equals(problemKey, result.getId()) || result.getArchived() == null
                || result.getReferenceReady() == null || result.getPublicationStatus() == null
                || !List.of("DRAFT", "PUBLISHED").contains(result.getPublicationStatus())
                || result.getPersonalStateAvailable() == null || result.getFavorite() == null || result.getSolved() == null) {
            throw ProblemHttpTransport.unavailable();
        }
        return result;
    }

    private void key(String key) {
        if (key == null || key.length() > 64 || !key.matches("(?:P[0-9]{5}|[a-z0-9]+(?:-[a-z0-9]+)*)")) throw new BusinessException(404, "PROBLEM_NOT_FOUND");
    }
}
