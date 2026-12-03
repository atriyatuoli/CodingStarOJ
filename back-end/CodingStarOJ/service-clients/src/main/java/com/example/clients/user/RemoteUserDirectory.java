package com.example.clients.user;

import cn.hutool.core.collection.ListUtil;
import com.example.common.exception.BusinessException;
import com.example.common.http.ServiceHeaders;
import com.example.common.properties.UserServiceProperties;
import com.example.common.user.UserProfileDirectory;
import com.example.common.web.auth.CurrentUser;
import com.example.common.web.auth.UserIdentityDirectory;
import com.example.pojo.dto.UserProfileBatchDTO;
import com.example.pojo.vo.CurrentUserVO;
import com.example.pojo.vo.UserProfileBatchVO;
import com.example.pojo.vo.UserPublicProfileVO;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Core adapter: discovered, bounded, read-only user facts; no local user-table fallback. */
@Service
public class RemoteUserDirectory implements UserProfileDirectory, UserIdentityDirectory {
    private static final int MAX_RESPONSE_BYTES = 262144;
    private final UserServiceProperties properties;
    private final ObjectMapper mapper;
    private final LoadBalancerClient loadBalancer;
    private final RestClient client;

    public RemoteUserDirectory(UserServiceProperties properties, ObjectMapper mapper, LoadBalancerClient loadBalancer) {
        this.properties = properties;
        this.mapper = mapper;
        this.loadBalancer = loadBalancer;
        var timeout = Duration.ofMillis(properties.getTimeoutMs());
        var requests = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(timeout).followRedirects(HttpClient.Redirect.NEVER).build());
        // Spring's JDK factory bounds response-body reads as well as connection/headers.
        requests.setReadTimeout(timeout);
        this.client = RestClient.builder().requestFactory(requests).build();
    }

    @Override
    public CurrentUser findIdentity(Long userId) {
        if (userId == null || userId <= 0) throw new BusinessException(400, "Invalid user ID");
        JsonNode data = exchange(HttpMethod.GET, "/internal/v1/users/" + userId + "/identity", null, true);
        if (data == null) return null;
        try {
            CurrentUserVO identity = mapper.treeToValue(data, CurrentUserVO.class);
            if (!userId.equals(identity.getUserId()) || identity.getRole() == null
                    || identity.getUsername() == null || identity.getUsername().isBlank()) throw unavailable();
            return new CurrentUser(identity.getUserId(), identity.getUsername(), identity.getNickname(), identity.getRole());
        } catch (JacksonException ex) {
            throw unavailable();
        }
    }

    @Override
    public UserProfileBatchVO findPublicProfiles(Collection<Long> userIds) {
        if (userIds == null || userIds.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new BusinessException(400, "Invalid user IDs");
        }
        List<Long> requested = userIds.stream().distinct().toList();
        List<UserPublicProfileVO> profiles = new ArrayList<>();
        List<Long> missing = new ArrayList<>();
        for (List<Long> batch : ListUtil.partition(requested, UserProfileBatchDTO.MAX_USER_IDS)) {
            JsonNode data = exchange(HttpMethod.POST, "/internal/v1/users/profiles/batch", new UserProfileBatchDTO(batch), false);
            UserProfileBatchVO result;
            try {
                result = mapper.treeToValue(data, UserProfileBatchVO.class);
            } catch (JacksonException ex) {
                throw unavailable();
            }
            requireCompleteBatch(batch, result);
            profiles.addAll(result.profiles());
            missing.addAll(result.missingUserIds());
        }
        return new UserProfileBatchVO(List.copyOf(profiles), List.copyOf(missing));
    }

    private void requireCompleteBatch(List<Long> requested, UserProfileBatchVO result) {
        if (result == null || result.profiles() == null || result.missingUserIds() == null) throw unavailable();
        Set<Long> remaining = new HashSet<>(requested);
        for (UserPublicProfileVO profile : result.profiles()) {
            if (profile == null || !remaining.remove(profile.userId())) throw unavailable();
        }
        for (Long missing : result.missingUserIds()) {
            if (!remaining.remove(missing)) throw unavailable();
        }
        if (!remaining.isEmpty()) throw unavailable();
    }

    private JsonNode exchange(HttpMethod method, String path, Object payload, boolean allowMissing) {
        try {
            URI origin = origin();
            var request = client.method(method).uri(origin.resolve(path))
                    .header(ServiceHeaders.INTERNAL_CALLER, properties.getCallerId())
                    .header(ServiceHeaders.INTERNAL_TOKEN, properties.getToken())
                    .header(ServiceHeaders.REQUEST_ID, ServiceHeaders.currentRequestId())
                    .accept(MediaType.APPLICATION_JSON);
            if (payload != null) request.contentType(MediaType.APPLICATION_JSON).body(payload);
            return request.exchange((sent, response) -> {
                int status = response.getStatusCode().value();
                if (status != 200 && !(allowMissing && status == 404)) throw unavailable();
                MediaType contentType = response.getHeaders().getContentType();
                if (contentType == null || !contentType.isCompatibleWith(MediaType.APPLICATION_JSON)) throw unavailable();
                byte[] body = response.getBody().readNBytes(MAX_RESPONSE_BYTES + 1);
                if (body.length > MAX_RESPONSE_BYTES) throw unavailable();
                JsonNode result = mapper.readTree(body);
                if (result == null) throw unavailable();
                if (status == 404 && result.path("code").asInt() == 404
                        && "USER_NOT_FOUND".equals(result.path("message").asText()) && !result.hasNonNull("data")) {
                    return null;
                }
                if (status != 200 || result.path("code").asInt() != 200 || !result.hasNonNull("data")) throw unavailable();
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
        return new BusinessException(503, "User service unavailable");
    }
}
