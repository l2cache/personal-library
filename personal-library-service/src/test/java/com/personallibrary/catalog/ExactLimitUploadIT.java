package com.personallibrary.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublisher;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.TestPdfFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Runs in the {@code largeFileTest} task with a 256 MB heap: files at the eligibility limits are generated on disk,
 * uploaded over real HTTP as a streamed multipart body and downloaded again, so any step that buffered a whole file
 * would run out of memory.
 */
@Tag("large")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ExactLimitUploadIT extends AbstractIntegrationTest {

    static final long LIMIT = 200L * 1024 * 1024;

    @Autowired
    Environment environment;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    ObjectMapper json;

    @TempDir
    Path dir;

    final HttpClient client = HttpClient.newHttpClient();

    @Test
    void exactly200MiBIsStoredStreamedAndDownloadedIdentically() throws Exception {
        assertThat(Runtime.getRuntime().maxMemory()).as("test JVM heap").isLessThan(300L * 1024 * 1024);
        Path file = TestPdfFactory.write(dir.resolve("limit.pdf"), 10, "exact-limit", LIMIT);
        assertThat(Files.size(file)).isEqualTo(LIMIT);
        String expected = sha256(file);

        HttpResponse<String> response = upload(file);

        assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
        JsonNode book = json.readTree(response.body());
        assertThat(book.get("sizeBytes").asLong()).isEqualTo(LIMIT);
        assertThat(book.get("sha256").asString()).isEqualTo(expected);
        assertThat(book.get("pageCount").asInt()).isEqualTo(10);

        // Download streams the large object back; compare by digest without holding the body.
        HttpResponse<InputStream> download = client.send(
                request("/api/books/" + book.get("id").asString() + "/file").GET().build(),
                BodyHandlers.ofInputStream());
        assertThat(download.statusCode()).isEqualTo(200);
        assertThat(sha256(download.body())).isEqualTo(expected);

        HttpResponse<byte[]> range = client.send(request("/api/books/" + book.get("id").asString() + "/file")
                .header("Range", "bytes=" + (LIMIT - 20) + "-").GET().build(), BodyHandlers.ofByteArray());
        assertThat(range.statusCode()).isEqualTo(206);
        assertThat(range.body()).hasSize(20);
    }

    @Test
    void oneByteOver200MiBIsRejectedAndLeavesNoLargeObject() throws Exception {
        Path file = TestPdfFactory.write(dir.resolve("over.pdf"), 10, "one-over", LIMIT + 1);
        assertThat(Files.size(file)).isEqualTo(LIMIT + 1);
        int before = largeObjects();

        HttpResponse<String> response = upload(file);

        assertThat(response.statusCode()).isEqualTo(413);
        assertThat(json.readTree(response.body()).get("code").asString()).isEqualTo("UPLOAD_TOO_LARGE");
        assertThat(largeObjects()).isEqualTo(before);
    }

    @Test
    void exactly2000PagesIsAcceptedAnd2001IsRejected() throws Exception {
        HttpResponse<String> accepted = upload(TestPdfFactory.write(dir.resolve("p2000.pdf"), 2000, "p2000", -1));
        assertThat(accepted.statusCode()).as(accepted.body()).isEqualTo(201);
        assertThat(json.readTree(accepted.body()).get("pageCount").asInt()).isEqualTo(2000);

        int before = largeObjects();
        HttpResponse<String> rejected = upload(TestPdfFactory.write(dir.resolve("p2001.pdf"), 2001, "p2001", -1));
        assertThat(rejected.statusCode()).isEqualTo(422);
        assertThat(json.readTree(rejected.body()).get("code").asString()).isEqualTo("UPLOAD_TOO_MANY_PAGES");
        assertThat(largeObjects()).isEqualTo(before);
    }

    private HttpResponse<String> upload(Path file) throws IOException, InterruptedException {
        String boundary = "----pl" + UUID.randomUUID();
        BodyPublisher body = BodyPublishers.concat(
                BodyPublishers.ofString("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; "
                        + "filename=\"" + file.getFileName() + "\"\r\nContent-Type: application/pdf\r\n\r\n",
                        StandardCharsets.UTF_8),
                BodyPublishers.ofFile(file),
                BodyPublishers.ofString("\r\n--" + boundary + "--\r\n", StandardCharsets.UTF_8));
        return client.send(request("/api/books").header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(body).build(), BodyHandlers.ofString());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + environment.getProperty("local.server.port")
                + path));
    }

    private int largeObjects() {
        return jdbc.sql("SELECT count(*) FROM pg_largeobject_metadata").query(Integer.class).single();
    }

    private static String sha256(Path file) throws Exception {
        try (InputStream in = Files.newInputStream(file)) {
            return sha256(in);
        }
    }

    private static String sha256(InputStream in) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (DigestInputStream digesting = new DigestInputStream(in, digest)) {
            digesting.transferTo(java.io.OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
