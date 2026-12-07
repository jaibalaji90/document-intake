package io.github.jaibalaji90.intake;

import static org.assertj.core.api.Assertions.assertThat;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class IntakeIntegrationTest {
    private static final EmbeddedPostgres POSTGRES = startPostgres();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private JobStore store;

    @Autowired
    private JobProcessor processor;

    @Autowired
    private TransactionTemplate transactions;

    @Autowired
    private ObjectMapper json;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl("postgres", "postgres"));
        registry.add("spring.datasource.username", () -> "postgres");
        registry.add("spring.datasource.password", () -> "");
    }

    @BeforeEach
    void clearJobs() {
        jdbc.sql("TRUNCATE document_job").update();
    }

    @AfterAll
    static void closeDatabase() throws IOException {
        POSTGRES.close();
    }

    @Test
    void workerPersistsMetadataAndApiReplaysAfterPayloadIsRemoved() throws Exception {
        byte[] source = utf8("hello world\r\ncafé 42\n");
        var submission = post("report-1", source);
        assertThat(submission.statusCode()).isEqualTo(202);
        UUID id = id(submission);
        assertThat(submission.headers().firstValue("location")).contains("/api/jobs/" + id);
        assertThat(json.readTree(get(id).body()).path("status").asString()).isEqualTo("QUEUED");

        assertThat(processor.processNext()).contains(id);

        var status = get(id);
        var result = json.readTree(status.body());
        assertThat(status.statusCode()).isEqualTo(200);
        assertThat(result.path("status").asString()).isEqualTo("COMPLETED");
        assertThat(result.path("byteCount").asInt()).isEqualTo(source.length);
        assertThat(result.path("lineCount").asInt()).isEqualTo(2);
        assertThat(result.path("wordCount").asInt()).isEqualTo(4);
        assertThat(result.path("sha256").asString()).matches("[a-f0-9]{64}");
        assertThat(result.path("completedAt").isString()).isTrue();
        assertThat(result.has("payload")).isFalse();
        assertThat(jdbc.sql("SELECT payload IS NULL FROM document_job").query(Boolean.class).single()).isTrue();
        assertThat(processor.processNext()).isEmpty();

        var replay = post("report-1", source);
        assertThat(replay.statusCode()).isEqualTo(200);
        assertThat(id(replay)).isEqualTo(id);
        assertThat(post("report-1", utf8("different input")).statusCode()).isEqualTo(409);
    }

    @Test
    void concurrentRequestsWithSameKeyCreateExactlyOneJob() throws Exception {
        try (var executor = Executors.newFixedThreadPool(8)) {
            var start = new CountDownLatch(1);
            var requests = new ArrayList<Future<HttpResponse<String>>>();
            for (int index = 0; index < 8; index++) {
                requests.add(executor.submit(() -> {
                    start.await();
                    return post("concurrent-key", utf8("shared document"));
                }));
            }
            start.countDown();

            var statuses = new ArrayList<Integer>();
            var ids = new ArrayList<UUID>();
            for (var pending : requests) {
                var response = pending.get(15, TimeUnit.SECONDS);
                statuses.add(response.statusCode());
                ids.add(id(response));
            }
            assertThat(statuses).containsExactlyInAnyOrder(202, 200, 200, 200, 200, 200, 200, 200);
            assertThat(ids).containsOnly(ids.getFirst());
            assertThat(jdbc.sql("SELECT count(*) FROM document_job").query(Long.class).single()).isEqualTo(1L);
        }
    }

    @Test
    void competingWorkerSkipsLockedJobAndRollbackMakesItAvailableAgain() throws Exception {
        UUID first = id(post("first", utf8("first document")));
        UUID second = id(post("second", utf8("second document")));

        try (var executor = Executors.newSingleThreadExecutor()) {
            transactions.executeWithoutResult(transaction -> {
                var claimed = store.claimNext().orElseThrow();
                assertThat(claimed.id()).isEqualTo(first);
                store.complete(first, new TextAnalysis.Result(1, 2));

                var otherWorker = executor.submit(processor::processNext);
                assertThat(otherWorker).succeedsWithin(Duration.ofSeconds(5)).isEqualTo(Optional.of(second));
                transaction.setRollbackOnly();
            });
        }

        assertThat(store.find(first).orElseThrow().status()).isEqualTo(DocumentJob.Status.QUEUED);
        assertThat(processor.processNext()).contains(first);
        assertThat(processor.processNext()).isEmpty();
    }

    @Test
    void rejectsMalformedInputAndUnknownJobIds() throws Exception {
        assertThat(post("bad key", utf8("text")).statusCode()).isEqualTo(400);
        assertThat(post(null, utf8("text")).statusCode()).isEqualTo(400);
        assertThat(post("empty", new byte[0]).statusCode()).isEqualTo(400);
        assertThat(post("malformed", new byte[]{(byte) 0xc3, 0x28}).statusCode()).isEqualTo(400);
        var maxLength = utf8("a".repeat(DocumentApi.MAX_BYTES));
        assertThat(post("exact-limit", maxLength).statusCode()).isEqualTo(202);
        assertThat(post("over-limit", new byte[DocumentApi.MAX_BYTES + 1]).statusCode()).isEqualTo(413);
        assertThat(get(UUID.randomUUID()).statusCode()).isEqualTo(404);
        assertThat(jdbc.sql("SELECT count(*) FROM document_job").query(Long.class).single()).isEqualTo(1L);
    }

    private HttpResponse<String> post(String key, byte[] payload) throws Exception {
        var request = HttpRequest.newBuilder(url("/api/jobs"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "text/plain; charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofByteArray(payload));
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(UUID id) throws Exception {
        var request = HttpRequest.newBuilder(url("/api/jobs/" + id)).timeout(Duration.ofSeconds(10)).build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private UUID id(HttpResponse<String> response) {
        return UUID.fromString(json.readTree(response.body()).path("id").asString());
    }

    private URI url(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static EmbeddedPostgres startPostgres() {
        try {
            return EmbeddedPostgres.builder().setServerConfig("unix_socket_directories", "").start();
        } catch (IOException exception) {
            throw new IllegalStateException("Could not start test PostgreSQL", exception);
        }
    }
}
