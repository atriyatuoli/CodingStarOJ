package com.example.clients.contest;

import cn.hutool.core.collection.ListUtil;
import com.example.common.contest.ContestFactsDirectory;
import com.example.common.exception.BusinessException;
import com.example.common.http.ServiceHeaders;
import com.example.common.properties.ContestServiceProperties;
import com.example.pojo.dto.ContestAdmissionDTO;
import com.example.pojo.dto.ProblemVisibilityDTO;
import com.example.pojo.vo.ContestAdmissionVO;
import com.example.pojo.vo.ContestScoringContextVO;
import com.example.pojo.vo.ProblemVisibilityVO;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Bounded, uncached facts. A failed owner is never replaced with local SQL or empty permission facts. */
@Service
@Primary
@ConditionalOnProperty(name = "contest-service.http-enabled", havingValue = "true")
public class RemoteContestFactsDirectory implements ContestFactsDirectory {
    private static final int MAX_RESPONSE_BYTES = 262144;
    private final ContestServiceProperties properties;
    private final ObjectMapper mapper;
    private final LoadBalancerClient loadBalancer;
    private final RestClient client;

    public RemoteContestFactsDirectory(ContestServiceProperties properties, ObjectMapper mapper,
                                       LoadBalancerClient loadBalancer) {
        this.properties = properties;
        this.mapper = mapper;
        this.loadBalancer = loadBalancer;
        var timeout = Duration.ofMillis(properties.getTimeoutMs());
        var requests = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NEVER).build());
        requests.setReadTimeout(timeout);
        this.client = RestClient.builder().requestFactory(requests).build();
    }

    @Override
    public ContestAdmissionVO admit(Long contestId, ContestAdmissionDTO request) {
        var result = decode(exchange(HttpMethod.POST, "/internal/v1/contests/" + contestId + "/admission", request),
                ContestAdmissionVO.class);
        if (!contestId.equals(result.contestId()) || !request.problemId().equals(result.problemId())
                || !request.userId().equals(result.userId()) || !request.receivedAt().equals(result.receivedAt())
                || request.teacher() != result.testSubmission() || result.scoringMode() == null
                || result.problemScore() < 1 || result.problemScore() > 100000) throw unavailable();
        return result;
    }

    @Override
    public Set<Long> hiddenProblemIds(Collection<Long> problemIds) {
        Set<Long> hidden = new LinkedHashSet<>();
        for (List<Long> batch : ListUtil.partition(problemIds.stream().distinct().toList(), ProblemVisibilityDTO.MAX_PROBLEM_IDS)) {
            var result = decode(exchange(HttpMethod.POST, "/internal/v1/contests/problems/visibility",
                    new ProblemVisibilityDTO(batch)), ProblemVisibilityVO.class);
            if (result.hiddenProblemIds() == null || !batch.containsAll(result.hiddenProblemIds())) throw unavailable();
            hidden.addAll(result.hiddenProblemIds());
        }
        return hidden;
    }

    @Override
    public List<Long> protectingContestIds(Long problemId) {
        return ids("/internal/v1/contests/problems/" + problemId + "/protection");
    }

    @Override
    public List<Long> affectedContestIds(Long problemId) {
        return ids("/internal/v1/contests/problems/" + problemId + "/affected");
    }

    @Override
    public ContestScoringContextVO scoringContext(Long contestId, Long problemId) {
        var result = decode(exchange(HttpMethod.GET, "/internal/v1/contests/" + contestId
                + "/problems/" + problemId + "/scoring", null), ContestScoringContextVO.class);
        if (!contestId.equals(result.contestId()) || !problemId.equals(result.problemId())
                || result.scoringMode() == null || result.problemScore() < 1 || result.problemScore() > 100000) throw unavailable();
        return result;
    }

    private List<Long> ids(String path) {
        Long[] ids = decode(exchange(HttpMethod.GET, path, null), Long[].class);
        if (java.util.Arrays.stream(ids).anyMatch(id -> id == null || id <= 0)) throw unavailable();
        return List.of(ids);
    }

    private <T> T decode(JsonNode data, Class<T> type) {
        try {
            T value = mapper.readerFor(type).with(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
                    .with(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                    .readValue(data);
            if (value == null) throw unavailable();
            return value;
        } catch (JacksonException ex) {
            throw unavailable();
        }
    }

    private JsonNode exchange(HttpMethod method, String path, Object payload) {
        try {
            var request = client.method(method).uri(origin().resolve(path))
                    .header(ServiceHeaders.INTERNAL_CALLER, properties.getCallerId())
                    .header(ServiceHeaders.INTERNAL_TOKEN, properties.getToken())
                    .header(ServiceHeaders.REQUEST_ID, ServiceHeaders.currentRequestId())
                    .accept(MediaType.APPLICATION_JSON);
            if (payload != null) request.contentType(MediaType.APPLICATION_JSON).body(payload);
            return request.exchange((sent, response) -> {
                int status = response.getStatusCode().value();
                MediaType contentType = response.getHeaders().getContentType();
                if (contentType == null || !contentType.isCompatibleWith(MediaType.APPLICATION_JSON)) throw unavailable();
                byte[] bytes = response.getBody().readNBytes(MAX_RESPONSE_BYTES + 1);
                if (bytes.length > MAX_RESPONSE_BYTES) throw unavailable();
                JsonNode result = mapper.readTree(bytes);
                if (result == null || result.path("code").asInt() != status) throw unavailable();
                if (status != 200) {
                    String message = result.path("message").asText();
                    boolean known = (status == 404 && Set.of("CONTEST_NOT_FOUND", "PROBLEM_NOT_FOUND").contains(message))
                            || (status == 409 && Set.of("CONTEST_NOT_STARTED", "CONTEST_ENDED").contains(message))
                            || (status == 403 && "NOT_REGISTERED".equals(message));
                    if (known) throw new BusinessException(status, message);
                    throw unavailable();
                }
                if (!result.hasNonNull("data")) throw unavailable();
                return result.get("data");
            });
        } catch (RestClientException | JacksonException | IllegalArgumentException | IllegalStateException ex) {
            throw unavailable();
        }
    }

    private URI origin() {
        URI uri;
        if (properties.isDiscoveryEnabled()) {
            var instance = loadBalancer.choose(properties.getServiceId());
            if (instance == null) throw unavailable();
            uri = instance.getUri();
        } else {
            uri = URI.create(properties.getBaseUrl());
        }
        if (properties.getToken() == null || properties.getToken().isBlank()
                || !("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))
                || uri.getHost() == null || uri.getUserInfo() != null || uri.getRawQuery() != null
                || uri.getFragment() != null || !(uri.getPath().isEmpty() || "/".equals(uri.getPath()))) throw unavailable();
        return uri;
    }

    private BusinessException unavailable() {
        return new BusinessException(503, "CONTEST_FACTS_UNAVAILABLE");
    }
}
