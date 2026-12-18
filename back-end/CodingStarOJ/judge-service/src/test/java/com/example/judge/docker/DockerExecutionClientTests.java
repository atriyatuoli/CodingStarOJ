package com.example.judge.docker;

import com.example.common.properties.JudgeProperties;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DockerExecutionClientTests {
    @Test
    void forcesHttp11ForDockerRawExecStreams() {
        JudgeProperties properties = new JudgeProperties();

        HttpClient client = DockerExecutionClient.createHttpClient(properties);

        assertThat(client.version()).isEqualTo(HttpClient.Version.HTTP_1_1);
    }

    @Test
    void readinessChecksEngineVersionAndConfiguredImage() throws IOException {
        List<String> paths = new ArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/", exchange -> {
            try {
                paths.add(exchange.getRequestURI().getPath());
                String path = exchange.getRequestURI().getPath();
                byte[] response;
                if ("/_ping".equals(path)) {
                    response = "OK".getBytes(StandardCharsets.UTF_8);
                } else if ("/version".equals(path)) {
                    response = "{\"ApiVersion\":\"1.43\"}".getBytes(StandardCharsets.UTF_8);
                } else if (path.startsWith("/images/")) {
                    response = "{\"Id\":\"sha256:test\"}".getBytes(StandardCharsets.UTF_8);
                } else if ("/containers/json".equals(path)) {
                    response = "[]".getBytes(StandardCharsets.UTF_8);
                } else {
                    exchange.sendResponseHeaders(404, -1);
                    return;
                }
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            JudgeProperties properties = new JudgeProperties();
            properties.getDocker().setHost("http://127.0.0.1:" + server.getAddress().getPort());
            properties.getDocker().setAllowInsecure(true);

            new DockerExecutionClient(properties, new tools.jackson.databind.ObjectMapper())
                    .requireReady();

            assertThat(paths).contains("/_ping", "/version");
            assertThat(paths).anyMatch(path -> path.startsWith("/images/"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void readinessRejectsAPingResponseThatIsNotOk() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/", exchange -> {
            try {
                String path = exchange.getRequestURI().getPath();
                byte[] response;
                if ("/_ping".equals(path)) {
                    response = "NOT_OK".getBytes(StandardCharsets.UTF_8);
                } else {
                    response = "{}".getBytes(StandardCharsets.UTF_8);
                }
                exchange.sendResponseHeaders("/_ping".equals(path) ? 200 : 404, response.length);
                exchange.getResponseBody().write(response);
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            JudgeProperties properties = new JudgeProperties();
            properties.getDocker().setHost("http://127.0.0.1:" + server.getAddress().getPort());
            properties.getDocker().setAllowInsecure(true);

            assertThatThrownBy(() -> new DockerExecutionClient(
                    properties, new tools.jackson.databind.ObjectMapper()).requireReady())
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("Docker Engine or the configured runner image is not ready");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void readinessRejectsAnImageResponseWithoutAnId() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/", exchange -> {
            try {
                String path = exchange.getRequestURI().getPath();
                byte[] response;
                if ("/_ping".equals(path)) {
                    response = "OK".getBytes(StandardCharsets.UTF_8);
                } else if ("/version".equals(path)) {
                    response = "{\"ApiVersion\":\"1.43\"}".getBytes(StandardCharsets.UTF_8);
                } else if (path.startsWith("/images/")) {
                    response = "{\"RepoTags\":[\"codingstaroj/judge-runner:case-reuse-v1\"]}".getBytes(StandardCharsets.UTF_8);
                } else {
                    exchange.sendResponseHeaders(404, -1);
                    return;
                }
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            JudgeProperties properties = new JudgeProperties();
            properties.getDocker().setHost("http://127.0.0.1:" + server.getAddress().getPort());
            properties.getDocker().setAllowInsecure(true);

            assertThatThrownBy(() -> new DockerExecutionClient(
                    properties, new tools.jackson.databind.ObjectMapper()).requireReady())
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("Docker Engine or the configured runner image is not ready");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void readinessFailureIsWrappedWithoutChangingTheLowLevelClientContract() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/", exchange -> {
            try {
                exchange.sendResponseHeaders(503, -1);
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            JudgeProperties properties = new JudgeProperties();
            properties.getDocker().setHost("http://127.0.0.1:" + server.getAddress().getPort());
            properties.getDocker().setAllowInsecure(true);

            assertThatThrownBy(() -> new DockerExecutionClient(
                    properties, new tools.jackson.databind.ObjectMapper()).requireReady())
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("Docker Engine or the configured runner image is not ready");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void readinessRejectsAMissingRunnerImage() {
        JudgeProperties properties = new JudgeProperties();
        properties.getDocker().setImage(" ");

        assertThatThrownBy(() -> new DockerExecutionClient(
                properties, new tools.jackson.databind.ObjectMapper()).requireReady())
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Docker Engine or the configured runner image is not ready");
    }

    @Test
    void readinessRejectsAnInvalidEngineVersionResponse() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/", exchange -> {
            try {
                String path = exchange.getRequestURI().getPath();
                byte[] response;
                if ("/_ping".equals(path)) {
                    response = "OK".getBytes(StandardCharsets.UTF_8);
                } else if ("/version".equals(path)) {
                    response = "not-json".getBytes(StandardCharsets.UTF_8);
                } else {
                    exchange.sendResponseHeaders(404, -1);
                    return;
                }
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            JudgeProperties properties = new JudgeProperties();
            properties.getDocker().setHost("http://127.0.0.1:" + server.getAddress().getPort());
            properties.getDocker().setAllowInsecure(true);

            assertThatThrownBy(() -> new DockerExecutionClient(
                    properties, new tools.jackson.databind.ObjectMapper()).requireReady())
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("Docker Engine or the configured runner image is not ready");
        } finally {
            server.stop(0);
        }
    }
    @Test
    void createsAndExtractsTarFile() {
        byte[] archive = DockerExecutionClient.createTarArchive(
                "main.cpp",
                "int main() {}\n".getBytes(StandardCharsets.UTF_8),
                0600
        );

        assertThat(DockerExecutionClient.extractFirstTarFile(archive, 1024))
                .isEqualTo("int main() {}\n".getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Oversized content is cut, not rejected. Throwing here turned any submission that printed
     * more than judge.max-output-bytes into a SYSTEM_ERROR with no case detail, instead of the
     * wrong answer it actually was.
     */
    @Test
    void cutsOversizedDownloadedFileInsteadOfFailing() {
        byte[] archive = DockerExecutionClient.createTarArchive(
                "out.txt",
                "too large".getBytes(StandardCharsets.UTF_8),
                0600
        );

        assertThat(DockerExecutionClient.extractFirstTarFile(archive, 3))
                .isEqualTo("too".getBytes(StandardCharsets.UTF_8));
        // The declared size is what lets the caller notice the cut and flag it.
        assertThat(DockerExecutionClient.tarEntrySize(archive)).isEqualTo(9L);
    }

    @Test
    void reportsTheFullEntrySizeWhenNothingWasCut() {
        byte[] archive = DockerExecutionClient.createTarArchive(
                "out.txt",
                "small".getBytes(StandardCharsets.UTF_8),
                0600
        );

        assertThat(DockerExecutionClient.extractFirstTarFile(archive, 1024)).hasSize(5);
        assertThat(DockerExecutionClient.tarEntrySize(archive)).isEqualTo(5L);
    }

    @Test
    void decodesMultiplexedDockerStreams() {
        byte[] stdout = frame(1, "hello\n");
        byte[] stderr = frame(2, "warning\n");
        byte[] payload = new byte[stdout.length + stderr.length];
        System.arraycopy(stdout, 0, payload, 0, stdout.length);
        System.arraycopy(stderr, 0, payload, stdout.length, stderr.length);

        var streams = DockerExecutionClient.decodeDockerStreams(payload);

        assertThat(streams.stdout()).isEqualTo("hello\n");
        assertThat(streams.stderr()).isEqualTo("warning\n");
    }

    @Test
    void rejectsTruncatedDockerStream() {
        assertThatThrownBy(() -> DockerExecutionClient.decodeDockerStreams(new byte[]{1, 0, 0}))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("truncated");
    }

    private byte[] frame(int stream, String content) {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        ByteBuffer buffer = ByteBuffer.allocate(8 + bytes.length).order(ByteOrder.BIG_ENDIAN);
        buffer.put((byte) stream);
        buffer.put(new byte[3]);
        buffer.putInt(bytes.length);
        buffer.put(bytes);
        return buffer.array();
    }
}
