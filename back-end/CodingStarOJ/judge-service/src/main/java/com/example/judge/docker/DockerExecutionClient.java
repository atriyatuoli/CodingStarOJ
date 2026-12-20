package com.example.judge.docker;

import com.example.common.properties.JudgeProperties;
import com.example.common.http.LimitedHttpBodySubscriber;
import com.example.judge.api.SandboxExecutionService.ExecutionAttempt;
import com.example.judge.api.SandboxExecutionService.ExecutionCall;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.HexFormat;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Containers belong to one execution attempt. Only a clean run on a capable
 * image may leave an idle container for the next case of that same attempt.
 */
@Component
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = "judge.engine", havingValue = "docker", matchIfMissing = true)
public class DockerExecutionClient {
    private static final Logger log = LoggerFactory.getLogger(DockerExecutionClient.class);
    private static final int TAR_BLOCK_SIZE = 512;
    private static final int DOCKER_ERROR_BYTES = 64 * 1024;
    private static final int MAX_RECLAIMS_PER_SCAN = 64;

    private final JudgeProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final ReentrantLock recoveryLock = new ReentrantLock();
    private final LinkedHashMap<CaseKey, IdleContainer> idle = new LinkedHashMap<>();
    private static final long REUSE_WINDOW_MS = 300_000;
    private static final long IDLE_NS = TimeUnit.SECONDS.toNanos(3);
    private String recoveryAfterId = "";
    private volatile ResourceStatus resourceStatus = new ResourceStatus(ResourceState.UNVERIFIED,
            null, null, 0, 0, 0, 0, 0);

    public DockerExecutionClient(JudgeProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        resourceScope();
        if (properties.getDocker().getRecoveryIntervalMs() < 100
                || properties.getDocker().getRecoveryIntervalMs() > 300_000
                || properties.getDocker().getCleanupGraceMs() < 0
                || properties.getDocker().getCleanupGraceMs() > 3_600_000
                || properties.getDocker().getCommandTimeoutMs() < 1
                || properties.getDocker().getCommandTimeoutMs() > 600_000) {
            throw new IllegalStateException("Invalid Docker recovery interval or cleanup grace");
        }
        this.httpClient = createHttpClient(properties);
    }

    static HttpClient createHttpClient(JudgeProperties properties) {
        // Docker exec/start returns an HTTP/1.1 raw multiplexed stream. If the JDK client
        // attempts an h2c upgrade, the first Docker stream frame is parsed as an HTTP/2 frame
        // and fails with MAX_FRAME_SIZE. Keep all Engine API traffic on HTTP/1.1.
        return HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofMillis(properties.getDocker().getConnectTimeoutMs()))
                .build();
    }

    /**
     * Fails fast when the configured Docker Engine or runner image cannot be used.
     * This intentionally checks only the control plane and image availability; the
     * development script additionally performs a disposable create/start/exec/delete smoke test.
     */
    public void requireReady() {
        readyImage();
    }

    private JsonNode readyImage() {
        boolean controlPlaneReady = false;
        try {
            JsonNode image = readinessCheck();
            controlPlaneReady = true;
            ResourceStatus status = resourceStatus;
            if (status.state() != ResourceState.READY || !fresh(status)) status = recoverExpiredResources();
            if (status.state() != ResourceState.READY || !fresh(status)) {
                throw new IllegalStateException("Sandbox resource recovery is not ready");
            }
            return image;
        } catch (RuntimeException ex) {
            if (!controlPlaneReady) markDockerUnavailable();
            // Do not echo a remote URL, response body, or any future credential-bearing
            // transport detail through the business API. The cause remains available to
            // server-side diagnostics when the caller logs it deliberately.
            throw new IllegalStateException(
                    "Docker Engine or the configured runner image is not ready", ex);
        }
    }

    private JsonNode readinessCheck() {
        String image = properties.getDocker().getImage();
        if (image == null || image.isBlank()) {
            throw new IllegalStateException("Docker runner image is not configured");
        }
        Duration timeout = readinessTimeout();
        DockerResponse ping = send("GET", "/_ping", null, null, timeout, 128);
        requireStatus(ping, 200, "ping Docker Engine");
        String pingBody = new String(ping.body(), StandardCharsets.UTF_8).trim();
        if (!"OK".equalsIgnoreCase(pingBody)) {
            throw new IllegalStateException("Docker ping response is not OK");
        }
        DockerResponse version = send("GET", "/version", null, null, timeout, 64 * 1024);
        requireStatus(version, 200, "read Docker Engine version");
        JsonNode versionJson = readJson(version.body(), "Docker version response");
        if (versionJson == null || !versionJson.isObject() || versionJson.isEmpty()) {
            throw new IllegalStateException("Docker version response is empty");
        }
        DockerResponse imageResponse = send(
                "GET",
                "/images/" + encode(image) + "/json",
                null,
                null,
                timeout,
                DOCKER_ERROR_BYTES
        );
        requireStatus(imageResponse, 200, "read configured Docker runner image");
        JsonNode imageJson = readJson(imageResponse.body(), "Docker runner image response");
        if (imageJson == null || !imageJson.isObject() || imageJson.isEmpty()
                || !imageJson.path("Id").isTextual() || imageJson.path("Id").asText().isBlank()) {
            throw new IllegalStateException("Docker runner image response is empty or has no image id");
        }
        return imageJson;
    }

    private Duration readinessTimeout() {
        long connect = Math.max(1000L, properties.getDocker().getConnectTimeoutMs());
        long command = Math.max(1000L, properties.getDocker().getCommandTimeoutMs());
        return Duration.ofMillis(Math.min(command, Math.max(1000L, connect * 2L)));
    }

    private boolean fresh(ResourceStatus status) {
        if (status.lastSuccessfulScanAt() == null) return false;
        long age = Duration.between(status.lastSuccessfulScanAt(), Instant.now()).toMillis();
        // Allow an in-progress bounded scan to finish without flapping at the scheduling edge.
        long freshness = Math.multiplyExact(2, Math.max(properties.getDocker().getRecoveryIntervalMs(),
                properties.getDocker().getCommandTimeoutMs()));
        return age >= 0 && age < freshness;
    }

    private void markDockerUnavailable() {
        ResourceStatus previous = resourceStatus;
        resourceStatus = new ResourceStatus(ResourceState.DOCKER_UNAVAILABLE, Instant.now(),
                previous.lastSuccessfulScanAt(), previous.activeContainers(), previous.expiredContainers(),
                previous.removedContainers(), previous.invalidContainers(), previous.cleanupFailures());
    }

    /** Reconcile Engine state after restart; Docker labels are the durable source of ownership. */
    public ResourceStatus recoverExpiredResources() {
        if (!recoveryLock.tryLock()) return resourceStatus;
        Instant observedAt = Instant.now();
        long scanBudget = Duration.ofMillis(Math.min(60_000, Math.max(properties.getDocker().getCommandTimeoutMs(),
                properties.getDocker().getRecoveryIntervalMs()))).toNanos();
        int active = 0, expired = 0, removed = 0, invalid = 0, failures = 0;
        int attempted = 0;
        try {
            String scope = resourceScope();
            ObjectNode filters = objectMapper.createObjectNode();
            filters.putArray("label").add("codingstaroj.sandbox=true")
                    .add("codingstaroj.resource-version=1").add("codingstaroj.scope=" + scope);
            DockerResponse response = send("GET", "/containers/json?all=true&filters="
                    + encode(objectMapper.writeValueAsString(filters)), null, null, commandTimeout(), 4 * 1024 * 1024);
            requireStatus(response, 200, "list managed sandbox resources");
            JsonNode containers = readJson(response.body(), "Docker resource list");
            if (!containers.isArray()) throw new IllegalStateException("Invalid Docker resource list");
            List<JsonNode> ordered = new ArrayList<>();
            containers.forEach(ordered::add);
            String after = recoveryAfterId;
            ordered.sort(Comparator.comparing((JsonNode node) -> node.path("Id").asText().compareTo(after) <= 0)
                    .thenComparing(node -> node.path("Id").asText()));
            long started = System.nanoTime();
            for (JsonNode container : ordered) {
                JsonNode labels = container.path("Labels");
                if (!SandboxResource.inScope(labels, scope)) continue;
                String id = container.path("Id").asText();
                SandboxResource resource;
                try {
                    resource = SandboxResource.read(labels, scope);
                    boolean named = false;
                    for (JsonNode name : container.path("Names")) {
                        named |= ("/" + resource.name()).equals(name.asText());
                    }
                    if (!id.matches("[0-9a-f]{64}") || !named) throw new IllegalArgumentException("Invalid resource identity");
                } catch (IllegalArgumentException ex) {
                    invalid++;
                    continue;
                }
                if (resource.expiresAt() > System.currentTimeMillis()) {
                    active++;
                    continue;
                }
                if (attempted >= MAX_RECLAIMS_PER_SCAN || System.nanoTime() - started >= scanBudget) {
                    expired++;
                    continue;
                }
                attempted++;
                recoveryAfterId = id; // Failed or slow candidates cannot occupy the start of every scan.
                try {
                    DockerResponse inspected = send("GET", "/containers/" + id + "/json", null, null,
                            commandTimeout(), DOCKER_ERROR_BYTES);
                    if (inspected.status() == 404) continue;
                    requireStatus(inspected, 200, "verify expired sandbox resource");
                    JsonNode current = readJson(inspected.body(), "Docker resource inspection");
                    if (!id.equals(current.path("Id").asText())
                            || !("/" + resource.name()).equals(current.path("Name").asText())
                            || !resource.equals(SandboxResource.read(current.path("Config").path("Labels"), scope))) {
                        invalid++;
                        continue;
                    }
                    DockerResponse deleted = send("DELETE", "/containers/" + id + "?force=true&v=true",
                            null, null, commandTimeout(), DOCKER_ERROR_BYTES);
                    if (deleted.status() != 404) requireStatus(deleted, 204, "reclaim expired sandbox resource");
                    removed++;
                    log.info("Expired sandbox reclaimed: resource={}, task={}, round={}, attempt={}, execution={}",
                            resource.id(), resource.call().attempt().taskId(), resource.call().attempt().round(),
                            resource.call().attempt().attemptId(), resource.call().executionId());
                } catch (DockerTransportException ex) {
                    expired++;
                    failures++;
                    throw ex; // Engine is unreachable: do not spend a fresh timeout on every remaining resource.
                } catch (RuntimeException ex) {
                    expired++;
                    failures++;
                    log.warn("Expired sandbox cleanup pending: resource={}, execution={}", resource.id(), resource.call().executionId());
                }
            }
            ResourceState state = invalid > 0 || failures > 0 || expired > 0 ? ResourceState.CLEANUP_PENDING : ResourceState.READY;
            resourceStatus = new ResourceStatus(state, observedAt,
                    state == ResourceState.READY ? Instant.now() : resourceStatus.lastSuccessfulScanAt(),
                    active, expired, removed, invalid, failures);
            log.info("Sandbox recovery: state={}, active={}, expired={}, removed={}, invalid={}, failures={}",
                    state, active, expired, removed, invalid, failures);
        } catch (RuntimeException ex) {
            resourceStatus = new ResourceStatus(ResourceState.DOCKER_UNAVAILABLE, observedAt,
                    resourceStatus.lastSuccessfulScanAt(), active, expired, removed, invalid, failures);
            log.warn("Sandbox recovery: state=DOCKER_UNAVAILABLE");
        } finally {
            recoveryLock.unlock();
        }
        return resourceStatus;
    }

    public ResourceStatus resourceStatus() {
        return resourceStatus;
    }

    private String resourceScope() {
        String scope = properties.getDocker().getResourceScope();
        if (scope == null || !scope.matches("[a-z0-9][a-z0-9_.-]{0,62}")) {
            throw new IllegalStateException("Invalid Docker resource ownership scope");
        }
        return scope;
    }

    private record CaseKey(ExecutionAttempt attempt, String image, String digest,
                           List<String> command, long memoryMb) {}

    private record IdleContainer(String id, long reuseUntil, long idleSince) {
        boolean expired() {
            return System.currentTimeMillis() >= reuseUntil || System.nanoTime() - idleSince >= IDLE_NS;
        }
    }

    private CaseKey caseKey(ContainerSpec spec, JsonNode image) {
        if (!properties.getDocker().isReuseCases() || spec.call() == null
                || spec.call().attempt().round() == null || spec.artifactPath() != null
                || spec.command().isEmpty() || !"/usr/local/bin/codingstar-sandbox".equals(spec.command().getFirst())
                || spec.uploads().size() != 2 || !spec.uploads().getFirst().archive()
                || spec.uploads().getLast().archive()
                || !"/work/input".equals(spec.uploads().getLast().targetPath())
                || !"1".equals(image.path("Config").path("Labels").path("codingstaroj.case-reuse").asText())) {
            return null;
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(spec.uploads().getFirst().content());
            return new CaseKey(spec.call().attempt(), image.path("Id").asText(),
                    HexFormat.of().formatHex(digest), spec.command(), spec.memoryMb());
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    // Removal under the lock transfers exclusive ownership to the request or the reaper.
    // Never hold the lock across Engine calls.
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 1000)
    public void reapIdle() {
        drain(false);
    }

    @jakarta.annotation.PreDestroy
    public void closeIdle() {
        drain(true);
    }

    private void drain(boolean all) {
        List<String> retiring = new ArrayList<>();
        synchronized (idle) {
            idle.values().removeIf(container -> {
                if (!all && !container.expired()) return false;
                retiring.add(container.id());
                return true;
            });
        }
        retiring.forEach(this::deleteContainer);
    }

    public ContainerResult execute(ContainerSpec spec) {
        long preparing = System.nanoTime();
        JsonNode image = readyImage();
        CaseKey key = caseKey(spec, image);
        IdleContainer previous = null;
        if (key != null) {
            synchronized (idle) {
                previous = idle.remove(key);
            }
            if (previous != null && previous.expired()) {
                deleteContainer(previous.id());
                previous = null;
            }
        }
        long reuseUntil = previous == null ? System.currentTimeMillis() + REUSE_WINDOW_MS : previous.reuseUntil();
        String containerId = previous == null ? createContainer(spec, key) : previous.id();
        boolean retained = false;
        try {
            if (previous == null) start(containerId);
            else log.info("Reusing sandbox: container={}, execution={}", containerId, spec.call().executionId());
            for (Upload upload : previous == null ? spec.uploads() : List.of(spec.uploads().getLast())) {
                if (upload.archive()) {
                    uploadArchive(containerId, upload.targetPath(), upload.content());
                } else {
                    uploadFile(containerId, upload.targetPath(), upload.content(), upload.mode());
                }
            }
            if (spec.call() != null) {
                var attempt = spec.call().attempt();
                log.info("judge.container.prepared task={} round={} attempt={} execution={} reused={} prepareUs={}",
                        attempt.taskId(), attempt.round(), attempt.attemptId(), spec.call().executionId(),
                        previous != null, TimeUnit.NANOSECONDS.toMicros(System.nanoTime() - preparing));
            }
            ExecResult execution;
            try {
                execution = executeCommand(containerId, spec, key != null);
            } catch (DockerTimeoutException ex) {
                kill(containerId);
                return new ContainerResult(124, true, false, "", "Sandbox timed out", null);
            }
            byte[] artifact = spec.artifactPath() == null
                    ? null
                    : downloadArchive(containerId, spec.artifactPath(), properties.getDocker().getMaxArtifactBytes());
            JsonNode state = inspect(containerId).path("State");
            boolean oom = state.path("OOMKilled").asBoolean(false);
            if (key != null && execution.exitCode() == 0 && state.path("Running").asBoolean(false)
                    && !state.path("OOMKilled").asBoolean(true) && System.currentTimeMillis() < reuseUntil) {
                IdleContainer evicted = null;
                synchronized (idle) {
                    retained = idle.putIfAbsent(key, new IdleContainer(containerId, reuseUntil, System.nanoTime())) == null;
                    if (idle.size() > Math.max(1, properties.getMaxConcurrentJobs())) {
                        evicted = idle.pollFirstEntry().getValue();
                    }
                }
                if (evicted != null) deleteContainer(evicted.id());
            }
            return new ContainerResult(
                    execution.exitCode(),
                    false,
                    oom,
                    execution.streams().stdout(),
                    execution.streams().stderr(),
                    artifact
            );
        } finally {
            if (!retained) deleteContainer(containerId);
        }
    }

    private String createContainer(ContainerSpec spec, CaseKey key) {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("Image", key == null ? properties.getDocker().getImage() : key.image());
        body.put("WorkingDir", "/work");
        body.put("StopSignal", "SIGKILL");
        body.putArray("Cmd").add("tail").add("-f").add("/dev/null");

        ObjectNode host = body.putObject("HostConfig");
        host.put("NetworkMode", "none");
        if (key != null) host.put("IpcMode", "private");
        // Source and compiled artifacts are uploaded through Docker's archive endpoint, which
        // rejects containers marked ReadonlyRootfs. Containers remain one-shot, unprivileged,
        // network-disabled and detached from host paths.
        host.put("ReadonlyRootfs", false);
        Integer layerMb = properties.getDocker().getWritableLayerMb();
        if (layerMb != null) {
            if (layerMb <= 0) throw new IllegalStateException("Docker writable-layer-mb must be positive");
            host.putObject("StorageOpt").put("size", layerMb + "m");
        }
        host.put("Privileged", false);
        host.put("Init", true);
        host.put("PidsLimit", properties.getDocker().getMaxProcesses());
        long memoryBytes = Math.max(16, spec.memoryMb()) * 1024L * 1024L;
        host.put("Memory", memoryBytes);
        host.put("MemorySwap", memoryBytes);
        host.put("NanoCpus", Math.max(100_000_000L,
                Math.round(properties.getDocker().getCpus() * 1_000_000_000L)));
        host.putArray("CapDrop").add("ALL");
        // The root supervisor needs only these capabilities to drop the child to an unprivileged
        // uid and kill that child on timeout. The submitted process loses them after setuid().
        host.putArray("CapAdd").add("SETUID").add("SETGID").add("KILL");
        host.putArray("SecurityOpt").add("no-new-privileges");
        ObjectNode tmpfs = host.putObject("Tmpfs");
        String temporaryOptions = "rw,nosuid,nodev,size="
                + properties.getDocker().getWorkspaceTmpfsMb() + "m,mode=1777,noexec";
        // Docker's archive endpoint reports success but writes below a mounted tmpfs on some
        // Engine/storage-driver combinations, leaving the uploaded file invisible in /work.
        // Keep /work in the disposable container layer and reserve tmpfs for compiler temp files.
        tmpfs.put("/tmp", temporaryOptions);

        String scope = resourceScope();
        if (properties.getDocker().getCleanupGraceMs() < 0) {
            throw new IllegalStateException("Invalid Docker resource ownership or cleanup grace");
        }
        long createdAt = System.currentTimeMillis();
        // Include create/start, uploads, exec creation/inspection, artifact/container inspection
        // and final removal. A running request retains its full worst-case transport budget.
        long transportBudget = Math.multiplyExact(properties.getDocker().getCommandTimeoutMs(),
                spec.uploads().size() + 7L);
        long lifetime = Math.addExact(Math.addExact(transportBudget, spec.timeout().toMillis()),
                properties.getDocker().getCleanupGraceMs());
        SandboxResource resource = new SandboxResource(UUID.randomUUID().toString().replace("-", ""),
                scope, spec.call() != null ? spec.call() : new ExecutionCall(
                ExecutionAttempt.verification(safeLabel(spec.owner())), UUID.randomUUID().toString()),
                createdAt, Math.addExact(createdAt, lifetime + (key == null ? 0 : REUSE_WINDOW_MS)));
        ObjectNode labels = body.putObject("Labels");
        resource.labels().forEach(labels::put);
        labels.put("codingstaroj.owner", safeLabel(spec.owner()));
        log.info("Sandbox resource creating: resource={}, task={}, round={}, attempt={}, execution={}, expiresAt={}",
                resource.id(), resource.call().attempt().taskId(), resource.call().attempt().round(),
                resource.call().attempt().attemptId(), resource.call().executionId(), resource.expiresAt());
        DockerResponse response = sendJson(
                "POST",
                "/containers/create?name=" + encode(resource.name()),
                body,
                commandTimeout(),
                DOCKER_ERROR_BYTES
        );
        requireStatus(response, 201, "create judge container");
        String id = readJson(response.body(), "Docker create response").path("Id").asText();
        if (id.isBlank()) {
            throw new IllegalStateException("Docker create response did not include a container id");
        }
        return id;
    }

    private void uploadFile(String containerId, String path, byte[] content, int mode) {
        String normalized = normalizePath(path);
        uploadArchive(containerId, parent(normalized), createTarArchive(
                fileName(normalized),
                content == null ? new byte[0] : content,
                mode
        ));
    }

    private void uploadArchive(String containerId, String targetPath, byte[] archive) {
        DockerResponse response = send(
                "PUT",
                "/containers/" + encode(containerId) + "/archive?path=" + encode(normalizePath(targetPath)),
                archive,
                "application/x-tar",
                commandTimeout(),
                DOCKER_ERROR_BYTES
        );
        requireStatus(response, 200, "upload judge file");
    }

    private byte[] downloadArchive(String containerId, String path, int maxBytes) {
        DockerResponse response = send(
                "GET",
                "/containers/" + encode(containerId) + "/archive?path=" + encode(normalizePath(path)),
                null,
                null,
                commandTimeout(),
                maxBytes + 1
        );
        if (response.status() == 404) {
            return null;
        }
        requireStatus(response, 200, "download compiled artifact");
        if (response.body().length > maxBytes) {
            throw new IllegalStateException("Compiled artifact exceeds the configured byte limit");
        }
        return response.body();
    }

    private void start(String containerId) {
        DockerResponse response = send(
                "POST",
                "/containers/" + encode(containerId) + "/start",
                new byte[0],
                "application/json",
                commandTimeout(),
                DOCKER_ERROR_BYTES
        );
        requireStatus(response, 204, "start judge container");
    }

    private ExecResult executeCommand(String containerId, ContainerSpec spec, boolean reuse) {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("AttachStdout", true);
        body.put("AttachStderr", true);
        body.put("Tty", false);
        body.put("WorkingDir", "/work");
        body.put("User", spec.user());
        var command = body.putArray("Cmd");
        command.add(spec.command().getFirst());
        if (reuse) command.add("--reuse").add("1");
        spec.command().stream().skip(1).forEach(command::add);
        DockerResponse created = sendJson(
                "POST",
                "/containers/" + encode(containerId) + "/exec",
                body,
                commandTimeout(),
                DOCKER_ERROR_BYTES
        );
        requireStatus(created, 201, "create sandbox exec");
        String execId = readJson(created.body(), "Docker exec response").path("Id").asText();
        if (execId.isBlank()) {
            throw new IllegalStateException("Docker exec response did not include an id");
        }

        ObjectNode startBody = objectMapper.createObjectNode();
        startBody.put("Detach", false);
        startBody.put("Tty", false);
        DockerResponse started = sendJson(
                "POST",
                "/exec/" + encode(execId) + "/start",
                startBody,
                spec.timeout(),
                spec.maxLogBytes()
        );
        requireStatus(started, 200, "start sandbox exec");

        DockerResponse inspected = send(
                "GET",
                "/exec/" + encode(execId) + "/json",
                null,
                null,
                commandTimeout(),
                DOCKER_ERROR_BYTES
        );
        requireStatus(inspected, 200, "inspect sandbox exec");
        JsonNode status = readJson(inspected.body(), "Docker exec inspect response");
        int exitCode = status.path("ExitCode").asInt(-1);
        if (reuse && (!status.path("Running").isBoolean() || status.path("Running").asBoolean()
                || !status.path("ExitCode").isIntegralNumber())) exitCode = -1;
        return new ExecResult(exitCode, decodeDockerStreams(started.body()));
    }

    private JsonNode inspect(String containerId) {
        DockerResponse response = send(
                "GET",
                "/containers/" + encode(containerId) + "/json",
                null,
                null,
                commandTimeout(),
                DOCKER_ERROR_BYTES
        );
        requireStatus(response, 200, "inspect judge container");
        return readJson(response.body(), "Docker inspect response");
    }

    private void kill(String containerId) {
        DockerResponse response = send(
                "POST",
                "/containers/" + encode(containerId) + "/kill?signal=KILL",
                new byte[0],
                "application/json",
                commandTimeout(),
                DOCKER_ERROR_BYTES
        );
        if (response.status() != 204 && response.status() != 409) {
            requireStatus(response, 204, "kill timed-out judge container");
        }
    }

    private void deleteContainer(String containerId) {
        try {
            DockerResponse response = send(
                    "DELETE",
                    "/containers/" + encode(containerId) + "?force=true&v=true",
                    null,
                    null,
                    commandTimeout(),
                    DOCKER_ERROR_BYTES
            );
            if (response.status() != 204 && response.status() != 404) {
                requireStatus(response, 204, "delete judge container");
            }
        } catch (Exception ex) {
            ResourceStatus previous = resourceStatus;
            ResourceState state = previous.state() == ResourceState.DOCKER_UNAVAILABLE
                    ? ResourceState.DOCKER_UNAVAILABLE : ResourceState.CLEANUP_PENDING;
            resourceStatus = new ResourceStatus(state, Instant.now(),
                    previous.lastSuccessfulScanAt(), previous.activeContainers(), previous.expiredContainers(),
                    previous.removedContainers(), previous.invalidContainers(), previous.cleanupFailures() + 1);
            log.warn("Sandbox removal failed; recovery required: container={}", containerId);
        }
    }

    private DockerResponse sendJson(
            String method,
            String path,
            JsonNode body,
            Duration timeout,
            int maxResponseBytes
    ) {
        try {
            return send(method, path, objectMapper.writeValueAsBytes(body), "application/json",
                    timeout, maxResponseBytes);
        } catch (JacksonException ex) {
            throw new IllegalStateException("Failed to serialize Docker request", ex);
        }
    }

    private DockerResponse send(
            String method,
            String path,
            byte[] body,
            String contentType,
            Duration timeout,
            int maxResponseBytes
    ) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl() + path))
                .version(HttpClient.Version.HTTP_1_1)
                .timeout(timeout);
        if (contentType != null) builder.header("Content-Type", contentType);
        builder.method(method, body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofByteArray(body));
        CompletableFuture<HttpResponse<byte[]>> pending = httpClient.sendAsync(builder.build(),
                info -> new LimitedHttpBodySubscriber(maxResponseBytes));
        try {
            HttpResponse<byte[]> response = pending.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
            return new DockerResponse(response.statusCode(), response.body());
        } catch (TimeoutException ex) {
            markDockerUnavailable();
            throw new DockerTimeoutException(ex);
        } catch (ExecutionException ex) {
            markDockerUnavailable();
            if (ex.getCause() instanceof HttpTimeoutException) throw new DockerTimeoutException(ex);
            throw new DockerTransportException("Docker API request failed", ex);
        } catch (InterruptedException ex) {
            markDockerUnavailable();
            Thread.currentThread().interrupt();
            throw new DockerTransportException("Docker API request interrupted", ex);
        } finally {
            // Local cancellation is not acknowledgement that Engine stopped its operation.
            if (!pending.isDone()) pending.cancel(true);
        }
    }

    private void requireStatus(DockerResponse response, int expected, String action) {
        if (response.status() == expected) return;
        String body = new String(response.body(), StandardCharsets.UTF_8);
        if (body.length() > 1000) body = body.substring(0, 1000);
        throw new IllegalStateException("Failed to " + action + ": Docker HTTP " + response.status()
                + (body.isBlank() ? "" : " - " + body));
    }

    private JsonNode readJson(byte[] bytes, String location) {
        try {
            return objectMapper.readTree(bytes);
        } catch (JacksonException ex) {
            throw new IllegalStateException(location + " is invalid JSON", ex);
        }
    }

    private String baseUrl() {
        String configured = properties.getDocker().getHost();
        if (configured == null || configured.isBlank()) {
            throw new IllegalStateException("JUDGE_DOCKER_HOST is not configured");
        }
        URI uri = URI.create(configured.trim());
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("https") && !(scheme.equals("http")
                && (properties.getDocker().isAllowInsecure() || isLoopback(uri.getHost())))) {
            throw new IllegalStateException(
                    "Remote Docker requires HTTPS/mTLS; plain HTTP is allowed only for loopback or explicit development mode"
            );
        }
        String value = uri.toString();
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    private boolean isLoopback(String host) {
        return host != null && (host.equalsIgnoreCase("localhost") || host.equals("127.0.0.1")
                || host.equals("::1") || host.equals("[::1]"));
    }

    private Duration commandTimeout() {
        return Duration.ofMillis(properties.getDocker().getCommandTimeoutMs());
    }

    private String normalizePath(String path) {
        if (path == null || path.isBlank()) throw new IllegalArgumentException("Container path is blank");
        String normalized = path.replace('\\', '/');
        while (normalized.contains("//")) normalized = normalized.replace("//", "/");
        if (!normalized.startsWith("/")) normalized = "/" + normalized;
        for (String part : normalized.split("/")) {
            if (part.equals("..")) throw new IllegalArgumentException("Container path contains traversal");
        }
        return normalized.length() > 1 && normalized.endsWith("/")
                ? normalized.substring(0, normalized.length() - 1)
                : normalized;
    }

    private String parent(String path) {
        int index = path.lastIndexOf('/');
        return index <= 0 ? "/" : path.substring(0, index);
    }

    private String fileName(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    private String safeLabel(String value) {
        String safe = value == null ? "job" : value.replaceAll("[^A-Za-z0-9_.-]", "-");
        return safe.isBlank() ? "job" : safe.substring(0, Math.min(safe.length(), 50));
    }

    private String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    static byte[] createTarArchive(String name, byte[] data, int mode) {
        if (name == null || name.isBlank() || name.contains("/") || name.length() > 100) {
            throw new IllegalArgumentException("Tar entry name is invalid: " + name);
        }
        byte[] header = new byte[TAR_BLOCK_SIZE];
        putAscii(header, 0, 100, name);
        putOctal(header, 100, 8, mode);
        putOctal(header, 108, 8, 0);
        putOctal(header, 116, 8, 0);
        putOctal(header, 124, 12, data.length);
        putOctal(header, 136, 12, System.currentTimeMillis() / 1000);
        Arrays.fill(header, 148, 156, (byte) ' ');
        header[156] = '0';
        putAscii(header, 257, 6, "ustar");
        putAscii(header, 263, 2, "00");
        long checksum = 0;
        for (byte value : header) checksum += value & 0xff;
        putOctal(header, 148, 8, checksum);

        int blocks = (data.length + TAR_BLOCK_SIZE - 1) / TAR_BLOCK_SIZE;
        ByteArrayOutputStream output = new ByteArrayOutputStream(
                TAR_BLOCK_SIZE + blocks * TAR_BLOCK_SIZE + TAR_BLOCK_SIZE * 2);
        output.writeBytes(header);
        output.writeBytes(data);
        output.writeBytes(new byte[blocks * TAR_BLOCK_SIZE - data.length]);
        output.writeBytes(new byte[TAR_BLOCK_SIZE * 2]);
        return output.toByteArray();
    }

    static long tarEntrySize(byte[] archive) {
        if (archive == null || archive.length < TAR_BLOCK_SIZE) {
            throw new IllegalStateException("Docker archive is empty");
        }
        return parseOctal(archive, 124, 12);
    }

    static byte[] extractFirstTarFile(byte[] archive, int maxBytes) {
        long size = tarEntrySize(archive);
        if (size < 0 || TAR_BLOCK_SIZE + size > archive.length) {
            throw new IllegalStateException("Docker archive is truncated");
        }
        int keep = (int) Math.min(size, Math.max(maxBytes, 0));
        return Arrays.copyOfRange(archive, TAR_BLOCK_SIZE, TAR_BLOCK_SIZE + keep);
    }

    static DockerStreams decodeDockerStreams(byte[] payload) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int offset = 0;
        while (offset < payload.length) {
            if (payload.length - offset < 8) throw new IllegalStateException("Docker stream frame is truncated");
            int stream = payload[offset] & 0xff;
            int length = ByteBuffer.wrap(payload, offset + 4, 4).order(ByteOrder.BIG_ENDIAN).getInt();
            offset += 8;
            if (length < 0 || payload.length - offset < length) {
                throw new IllegalStateException("Docker stream payload is truncated");
            }
            if (stream == 1) stdout.write(payload, offset, length);
            else if (stream == 2) stderr.write(payload, offset, length);
            offset += length;
        }
        return new DockerStreams(stdout.toString(StandardCharsets.UTF_8), stderr.toString(StandardCharsets.UTF_8));
    }

    private static void putAscii(byte[] target, int offset, int length, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(bytes, 0, target, offset, Math.min(bytes.length, length));
    }

    private static void putOctal(byte[] target, int offset, int length, long value) {
        String octal = Long.toOctalString(value);
        putAscii(target, offset, length,
                "0".repeat(Math.max(0, length - octal.length() - 1)) + octal + "\0");
    }

    private static long parseOctal(byte[] source, int offset, int length) {
        String value = new String(source, offset, length, StandardCharsets.US_ASCII)
                .replace("\0", "").trim();
        return value.isEmpty() ? 0 : Long.parseLong(value, 8);
    }

    public record Upload(String targetPath, byte[] content, int mode, boolean archive) {
        public static Upload file(String targetPath, byte[] content, int mode) {
            return new Upload(targetPath, content, mode, false);
        }

        public static Upload archive(String targetPath, byte[] content) {
            return new Upload(targetPath, content, 0, true);
        }
    }

    public record ContainerSpec(
            String owner,
            String user,
            List<String> command,
            List<Upload> uploads,
            long memoryMb,
            Duration timeout,
            int maxLogBytes,
            String artifactPath,
            ExecutionCall call
    ) {
        public ContainerSpec(String owner, String user, List<String> command, List<Upload> uploads,
                             long memoryMb, Duration timeout, int maxLogBytes, String artifactPath) {
            this(owner, user, command, uploads, memoryMb, timeout, maxLogBytes, artifactPath, null);
        }

        public ContainerSpec {
            command = List.copyOf(command);
            uploads = List.copyOf(uploads);
        }
    }

    public record ContainerResult(
            int exitCode,
            boolean externallyTimedOut,
            boolean oomKilled,
            String stdout,
            String stderr,
            byte[] artifact
    ) {
    }

    public enum ResourceState { UNVERIFIED, READY, DOCKER_UNAVAILABLE, CLEANUP_PENDING }

    public record ResourceStatus(ResourceState state, Instant observedAt, Instant lastSuccessfulScanAt,
                                 int activeContainers, int expiredContainers, int removedContainers,
                                 int invalidContainers, int cleanupFailures) {
    }

    static record DockerStreams(String stdout, String stderr) {
    }

    private record DockerResponse(int status, byte[] body) {
    }

    private record ExecResult(int exitCode, DockerStreams streams) {
    }

    private static class DockerTransportException extends IllegalStateException {
        private DockerTransportException(String message, Throwable cause) { super(message, cause); }
    }

    private static final class DockerTimeoutException extends DockerTransportException {
        private DockerTimeoutException(Throwable cause) {
            super("Docker API request timed out", cause);
        }
    }
}
