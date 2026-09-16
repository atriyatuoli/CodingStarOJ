package com.example.server.judge.docker;

import com.example.common.properties.JudgeProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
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
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Minimal Docker Engine client for one-shot judge containers.
 *
 * <p>Every call creates a one-shot container, uploads the required files, runs the trusted
 * supervisor as an attached exec, reads bounded output and removes the container. No user process
 * survives a test case and the web application never builds shell commands from submitted data.</p>
 */
@Component
public class DockerExecutionClient {
    private static final Logger log = LoggerFactory.getLogger(DockerExecutionClient.class);
    private static final int TAR_BLOCK_SIZE = 512;
    private static final int DOCKER_ERROR_BYTES = 64 * 1024;

    private final JudgeProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public DockerExecutionClient(JudgeProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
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
        try {
            readinessCheck();
        } catch (RuntimeException ex) {
            // Do not echo a remote URL, response body, or any future credential-bearing
            // transport detail through the business API. The cause remains available to
            // server-side diagnostics when the caller logs it deliberately.
            throw new IllegalStateException(
                    "Docker Engine or the configured runner image is not ready", ex);
        }
    }

    private void readinessCheck() {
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
    }

    private Duration readinessTimeout() {
        long connect = Math.max(1000L, properties.getDocker().getConnectTimeoutMs());
        long command = Math.max(1000L, properties.getDocker().getCommandTimeoutMs());
        return Duration.ofMillis(Math.min(command, Math.max(1000L, connect * 2L)));
    }

    public ContainerResult execute(ContainerSpec spec) {
        String containerId = createContainer(spec);
        try {
            start(containerId);
            for (Upload upload : spec.uploads()) {
                if (upload.archive()) {
                    uploadArchive(containerId, upload.targetPath(), upload.content());
                } else {
                    uploadFile(containerId, upload.targetPath(), upload.content(), upload.mode());
                }
            }
            ExecResult execution;
            try {
                execution = executeCommand(containerId, spec);
            } catch (DockerTimeoutException ex) {
                kill(containerId);
                return new ContainerResult(124, true, false, "", "Sandbox timed out", null);
            }
            byte[] artifact = spec.artifactPath() == null
                    ? null
                    : downloadArchive(containerId, spec.artifactPath(), properties.getDocker().getMaxArtifactBytes());
            return new ContainerResult(
                    execution.exitCode(),
                    false,
                    inspect(containerId).path("State").path("OOMKilled").asBoolean(false),
                    execution.streams().stdout(),
                    execution.streams().stderr(),
                    artifact
            );
        } finally {
            deleteContainer(containerId);
        }
    }

    private String createContainer(ContainerSpec spec) {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("Image", properties.getDocker().getImage());
        body.put("WorkingDir", "/work");
        body.put("StopSignal", "SIGKILL");
        body.putArray("Cmd").add("tail").add("-f").add("/dev/null");

        ObjectNode host = body.putObject("HostConfig");
        host.put("NetworkMode", "none");
        // Source and compiled artifacts are uploaded through Docker's archive endpoint, which
        // rejects containers marked ReadonlyRootfs. Containers remain one-shot, unprivileged,
        // network-disabled and detached from host paths.
        host.put("ReadonlyRootfs", false);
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

        ObjectNode labels = body.putObject("Labels");
        labels.put("codingstaroj.sandbox", "true");
        labels.put("codingstaroj.owner", safeLabel(spec.owner()));

        String name = "codingstaroj-" + safeLabel(spec.owner()) + "-"
                + UUID.randomUUID().toString().replace("-", "");
        DockerResponse response = sendJson(
                "POST",
                "/containers/create?name=" + encode(name),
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

    private ExecResult executeCommand(String containerId, ContainerSpec spec) {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("AttachStdout", true);
        body.put("AttachStderr", true);
        body.put("Tty", false);
        body.put("WorkingDir", "/work");
        body.put("User", spec.user());
        spec.command().forEach(body.putArray("Cmd")::add);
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
        int exitCode = readJson(inspected.body(), "Docker exec inspect response")
                .path("ExitCode").asInt(-1);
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
            log.error("Failed to delete judge container {}", containerId, ex);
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
        } catch (JsonProcessingException ex) {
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
        try {
            HttpResponse<InputStream> response = httpClient.send(
                    builder.build(), HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream input = response.body()) {
                byte[] bytes = input.readNBytes(Math.max(1, maxResponseBytes) + 1);
                if (bytes.length > maxResponseBytes) {
                    throw new IllegalStateException("Docker response exceeds the configured byte limit");
                }
                return new DockerResponse(response.statusCode(), bytes);
            }
        } catch (HttpTimeoutException ex) {
            throw new DockerTimeoutException(ex);
        } catch (IOException ex) {
            throw new IllegalStateException("Docker API request failed: " + method + " " + path, ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Docker API request interrupted", ex);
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
        } catch (IOException ex) {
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
            String artifactPath
    ) {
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

    static record DockerStreams(String stdout, String stderr) {
    }

    private record DockerResponse(int status, byte[] body) {
    }

    private record ExecResult(int exitCode, DockerStreams streams) {
    }

    private static final class DockerTimeoutException extends RuntimeException {
        private DockerTimeoutException(Throwable cause) {
            super(cause);
        }
    }
}
