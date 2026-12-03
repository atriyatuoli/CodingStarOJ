package com.example.judge.docker;

import com.example.common.properties.JudgeProperties;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpExchange;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Comparator;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class DockerResourceRecoveryTests {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void repeatedlyFailingResourcesCannotStarveLaterExpiredResources() throws Exception {
        try (Engine engine = new Engine()) {
            for (int i = 1; i <= 65; i++) {
                engine.add("a", "codingstaroj-default", 946684810000L);
                ObjectNode entry = engine.containers.remove("a".repeat(64));
                String id = String.format("%064x", i);
                String resource = String.format("%032x", i);
                entry.put("Id", id).put("Name", "/codingstaroj-" + resource);
                ((ObjectNode) entry.path("Config").path("Labels")).put("codingstaroj.resource", resource);
                engine.containers.put(id, entry);
            }
            engine.onlyDeletableId = String.format("%064x", 65);
            DockerExecutionClient client = engine.client();

            client.recoverExpiredResources();
            client.recoverExpiredResources();

            assertThat(engine.containers).doesNotContainKey(engine.onlyDeletableId);
            assertThat(engine.containers).hasSize(64);
        }
    }

    @Test
    void stalledDockerResponseCannotBlockRecoveryAndItsNextSuccessfulScan() throws Exception {
        try (Engine engine = new Engine()) {
            engine.stallList = true;
            DockerExecutionClient client = engine.client();
            try {
                assertTimeoutPreemptively(Duration.ofSeconds(2), () ->
                        assertThat(client.recoverExpiredResources().state().name()).isEqualTo("DOCKER_UNAVAILABLE"));
            } finally {
                engine.stallList = false;
                engine.releaseList.countDown();
            }
            assertThat(client.recoverExpiredResources().state().name()).isEqualTo("READY");
        }
    }

    @Test
    void cleanupFailureBlocksNewExecutionAndAnotherInstanceCanRecoverAfterRestart() throws Exception {
        try (Engine engine = new Engine()) {
            engine.add("a", "codingstaroj-default", 946684810000L);
            engine.failDelete = true;
            DockerExecutionClient client = engine.client();

            var failed = client.recoverExpiredResources();

            assertThat(failed.state().name()).isEqualTo("CLEANUP_PENDING");
            assertThat(failed.expiredContainers()).isEqualTo(1);
            assertThatThrownBy(client::requireReady).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> client.execute(new DockerExecutionClient.ContainerSpec(
                    "blocked", "0:0", List.of("true"), List.of(), 32,
                    Duration.ofMillis(1000), 1024, null))).isInstanceOf(IllegalStateException.class);
            assertThat(engine.creates.get()).isZero();

            engine.failDelete = false;
            DockerExecutionClient restarted = engine.client();
            var recovered = restarted.recoverExpiredResources();

            assertThat(recovered.state().name()).isEqualTo("READY");
            assertThat(recovered.removedContainers()).isEqualTo(1);
            assertThat(engine.containers).isEmpty();
            restarted.requireReady();
        }
    }

    @Test
    void recoveryRemovesOnlyExpiredResourcesWithCompleteOwnershipEvidence() throws Exception {
        try (Engine engine = new Engine()) {
            engine.add("a", "codingstaroj-default", 946684810000L);
            engine.add("b", "codingstaroj-default", 4102444800000L); // valid until 2100
            engine.add("c", "another-deployment", 946684810000L);
            engine.add("d", "codingstaroj-default", 946684810000L);
            ((ObjectNode) engine.containers.get("d".repeat(64)).path("Config").path("Labels"))
                    .remove("codingstaroj.expires-at");
            engine.add("e", "codingstaroj-default", 946684810000L);
            ((ObjectNode) engine.containers.get("e".repeat(64)).path("Config").path("Labels"))
                    .remove("codingstaroj.sandbox");
            engine.add("f", "codingstaroj-default", 946684810000L);
            engine.containers.get("f".repeat(64)).put("Name", "/unrelated-container");

            var status = engine.client().recoverExpiredResources();

            assertThat(status.removedContainers()).isEqualTo(1);
            assertThat(engine.containers.keySet()).containsExactlyInAnyOrder(
                    "b".repeat(64), "c".repeat(64), "d".repeat(64), "e".repeat(64), "f".repeat(64));
        }
    }

    @Test
    void lostCreateResponseStillLeavesIdentifiableExpiringPlatformResource() throws Exception {
        AtomicReference<JsonNode> created = new AtomicReference<>();
        AtomicReference<String> name = new AtomicReference<>();
        HttpServer engine = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        engine.createContext("/", exchange -> {
            try {
                String path = exchange.getRequestURI().getPath();
                if (path.equals("/containers/create")) {
                    created.set(mapper.readTree(exchange.getRequestBody().readAllBytes()));
                    name.set(exchange.getRequestURI().getRawQuery());
                    return; // Engine accepted the create, but its HTTP response was lost.
                }
                String body = switch (path) {
                    case "/_ping" -> "OK";
                    case "/version" -> "{\"ApiVersion\":\"1.45\"}";
                    case "/containers/json" -> "[]";
                    default -> "{\"Id\":\"sha256:runner\"}";
                };
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            } finally {
                exchange.close();
            }
        });
        engine.start();
        try {
            JudgeProperties properties = new JudgeProperties();
            properties.getDocker().setHost("http://127.0.0.1:" + engine.getAddress().getPort());
            properties.getDocker().setCommandTimeoutMs(500);
            properties.getDocker().setWritableLayerMb(512);
            DockerExecutionClient client = new DockerExecutionClient(properties, mapper);
            long before = System.currentTimeMillis();

            assertThatThrownBy(() -> client.execute(new DockerExecutionClient.ContainerSpec(
                    "legacy-job", "0:0", List.of("true"), List.of(), 32,
                    Duration.ofMillis(1000), 1024, null))).isInstanceOf(IllegalStateException.class);

            assertThat(created.get().at("/HostConfig/StorageOpt/size").asText()).isEqualTo("512m");
            JsonNode labels = created.get().path("Labels");
            assertThat(labels.path("codingstaroj.scope").asText()).isEqualTo("codingstaroj-default");
            assertThat(labels.path("codingstaroj.resource-version").asText()).isEqualTo("1");
            assertThat(labels.path("codingstaroj.task").asText()).isEqualTo("legacy-job");
            assertThat(labels.path("codingstaroj.attempt").asText()).isNotBlank();
            assertThat(labels.path("codingstaroj.execution").asText()).matches("[0-9a-f-]{36}");
            assertThat(labels.path("codingstaroj.created-at").asLong()).isGreaterThanOrEqualTo(before);
            assertThat(labels.path("codingstaroj.expires-at").asLong()).isGreaterThan(before + 34_000);
            assertThat(name.get()).isEqualTo("name=codingstaroj-" + labels.path("codingstaroj.resource").asText());
        } finally {
            engine.stop(0);
        }
    }

    private class Engine implements AutoCloseable {
        private final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        private final Map<String, ObjectNode> containers = new ConcurrentHashMap<>();
        private final AtomicInteger creates = new AtomicInteger();
        private boolean failDelete;
        private String onlyDeletableId;
        private volatile boolean stallList;
        private final CountDownLatch releaseList = new CountDownLatch(1);

        Engine() throws Exception {
            server.createContext("/", this::handle);
            server.start();
        }

        DockerExecutionClient client() {
            JudgeProperties properties = new JudgeProperties();
            properties.getDocker().setHost("http://127.0.0.1:" + server.getAddress().getPort());
            properties.getDocker().setCommandTimeoutMs(500);
            return new DockerExecutionClient(properties, mapper);
        }

        void add(String digit, String scope, long expiresAt) {
            ObjectNode container = mapper.createObjectNode();
            container.put("Id", digit.repeat(64));
            container.put("Name", "/codingstaroj-" + digit.repeat(32));
            ObjectNode labels = container.putObject("Config").putObject("Labels");
            labels.put("codingstaroj.sandbox", "true");
            labels.put("codingstaroj.resource-version", "1");
            labels.put("codingstaroj.scope", scope);
            labels.put("codingstaroj.resource", digit.repeat(32));
            labels.put("codingstaroj.task", "task-71");
            labels.put("codingstaroj.round", "3");
            labels.put("codingstaroj.attempt", "12");
            labels.put("codingstaroj.execution", "fedcad84-647f-49ea-ae48-c5dc069477e4");
            labels.put("codingstaroj.created-at", "946684800000");
            labels.put("codingstaroj.expires-at", Long.toString(expiresAt));
            containers.put(digit.repeat(64), container);
        }

        private void handle(HttpExchange exchange) throws java.io.IOException {
            try {
                String path = exchange.getRequestURI().getPath();
                Object response;
                int status = 200;
                if (path.equals("/containers/json")) {
                    if (stallList) {
                        exchange.sendResponseHeaders(200, 100);
                        exchange.getResponseBody().write('[');
                        exchange.getResponseBody().flush();
                        try {
                            releaseList.await();
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                        }
                        return;
                    }
                    var list = mapper.createArrayNode();
                    containers.values().stream().sorted(Comparator.comparing(container -> container.path("Id").asText()))
                            .forEach(container -> {
                        ObjectNode entry = list.addObject();
                        entry.put("Id", container.path("Id").asText());
                        entry.putArray("Names").add(container.path("Name").asText());
                        entry.set("Labels", container.path("Config").path("Labels"));
                    });
                    response = list;
                } else if (path.equals("/containers/create")) {
                    creates.incrementAndGet();
                    response = null;
                    status = 503;
                } else if (path.startsWith("/containers/")) {
                    String id = path.split("/")[2];
                    if (exchange.getRequestMethod().equals("DELETE")) {
                        status = failDelete || (onlyDeletableId != null && !onlyDeletableId.equals(id))
                                ? 503 : containers.remove(id) == null ? 404 : 204;
                        response = null;
                    } else {
                        response = containers.get(id);
                        if (response == null) status = 404;
                    }
                } else {
                    response = path.equals("/_ping") ? "OK"
                            : path.equals("/version") ? Map.of("ApiVersion", "1.45") : Map.of("Id", "sha256:runner");
                }
                byte[] bytes = response == null ? new byte[0] : response instanceof String text
                        ? text.getBytes(StandardCharsets.UTF_8) : mapper.writeValueAsBytes(response);
                exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
                if (bytes.length > 0) exchange.getResponseBody().write(bytes);
            } finally {
                exchange.close();
            }
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
