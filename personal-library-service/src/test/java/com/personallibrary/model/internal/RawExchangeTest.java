package com.personallibrary.model.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.personallibrary.model.MediaAttachment;

import tools.jackson.databind.json.JsonMapper;

/** What {@link RawExchange} and {@link MediaRedactor} keep of a vendor request and response. */
class RawExchangeTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final byte[] PNG = new byte[2048];

    static {
        for (int i = 0; i < PNG.length; i++) {
            PNG[i] = (byte) (i * 7);
        }
    }

    private static final String B64 = Base64.getEncoder().encodeToString(PNG);

    @AfterEach
    void defaultLimit() {
        RawExchange.configure(0);
    }

    private Map<String, Object> stored(RawExchange exchange, String requestJson) {
        exchange.begin(requestJson.getBytes(StandardCharsets.UTF_8)).response(200, "{}".getBytes());
        return exchange.asResponse();
    }

    @SuppressWarnings("unchecked")
    private Object sent(RawExchange exchange) {
        return exchange.requestBodies().get(0);
    }

    // ----- redaction: the media positions of the vendor schemas

    @Test
    void anAnthropicImageSourceIsReplacedByItsDescriptorWithTheSource() {
        MediaAttachment image = new MediaAttachment("image/png", PNG, "book:1/COVER");
        RawExchange exchange = new RawExchange().withMedia(List.of(image));

        stored(exchange, "{\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"image\",\"source\":"
                + "{\"type\":\"base64\",\"media_type\":\"image/png\",\"data\":\"" + B64 + "\"}}]}]}");

        String json = JSON.writeValueAsString(sent(exchange));
        assertThat(json).doesNotContain(B64.substring(0, 100)).contains("\"redacted\":\"media\"")
                .contains(image.sha256()).contains("book:1/COVER").contains("\"bytes\":" + PNG.length);
    }

    @Test
    void anAnthropicDocumentSourceIsRedactedToo() {
        RawExchange exchange = new RawExchange();

        stored(exchange, "{\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"document\",\"source\":"
                + "{\"type\":\"base64\",\"media_type\":\"application/pdf\",\"data\":\"" + B64 + "\"}}]}]}");

        String json = JSON.writeValueAsString(sent(exchange));
        assertThat(json).doesNotContain(B64.substring(0, 100)).contains("application/pdf").contains("\"redacted\"");
    }

    @Test
    void mediaNestedInAToolResultIsRedacted() {
        RawExchange exchange = new RawExchange();

        stored(exchange, "{\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"tool_result\","
                + "\"tool_use_id\":\"t1\",\"content\":[{\"type\":\"text\",\"text\":\"page\"},{\"type\":\"image\","
                + "\"source\":{\"type\":\"base64\",\"media_type\":\"image/jpeg\",\"data\":\"" + B64 + "\"}}]}]}]}");

        String json = JSON.writeValueAsString(sent(exchange));
        assertThat(json).doesNotContain(B64.substring(0, 100)).contains("image/jpeg").contains("\"text\":\"page\"");
    }

    @Test
    void severalAttachmentsKeepTheirOwnDescriptors() {
        byte[] other = Arrays.copyOf(PNG, 1000);
        MediaAttachment first = new MediaAttachment("image/png", PNG, "book:1/COVER");
        MediaAttachment second = new MediaAttachment("image/png", other, "book:1/BACK");
        RawExchange exchange = new RawExchange().withMedia(List.of(first, second));
        String part = "{\"type\":\"image\",\"source\":{\"type\":\"base64\",\"media_type\":\"image/png\",\"data\":\"%s\"}}";

        stored(exchange, "{\"content\":[" + part.formatted(B64) + "," + part.formatted(
                Base64.getEncoder().encodeToString(other)) + "]}");

        String json = JSON.writeValueAsString(sent(exchange));
        assertThat(json).contains("book:1/COVER").contains("book:1/BACK").contains(first.sha256())
                .contains(second.sha256());
    }

    @Test
    void openAiChatImageUrlFilePartAndAudioAreRedacted() {
        RawExchange exchange = new RawExchange();

        stored(exchange, "{\"messages\":[{\"role\":\"user\",\"content\":["
                + "{\"type\":\"image_url\",\"image_url\":{\"url\":\"data:image/png;base64," + B64 + "\"}},"
                + "{\"type\":\"file\",\"file\":{\"filename\":\"a.pdf\",\"file_data\":\"data:application/pdf;base64,"
                + B64 + "\"}},"
                + "{\"type\":\"input_audio\",\"input_audio\":{\"data\":\"" + B64 + "\",\"format\":\"wav\"}},"
                + "{\"type\":\"image_url\",\"image_url\":{\"url\":\"https://example.org/x.png\"}}]}]}");

        String json = JSON.writeValueAsString(sent(exchange));
        assertThat(json).doesNotContain(B64.substring(0, 100)).contains("image/png").contains("application/pdf")
                .contains("audio/wav").contains("a.pdf").contains("https://example.org/x.png");
    }

    @Test
    void openAiResponsesInputImageAndInputFileAreRedacted() {
        RawExchange exchange = new RawExchange();

        stored(exchange, "{\"input\":[{\"role\":\"user\",\"content\":["
                + "{\"type\":\"input_image\",\"image_url\":\"data:image/jpeg;base64," + B64 + "\"},"
                + "{\"type\":\"input_file\",\"filename\":\"b.pdf\",\"file_data\":\"data:application/pdf;base64," + B64
                + "\"}]}]}");

        String json = JSON.writeValueAsString(sent(exchange));
        assertThat(json).doesNotContain(B64.substring(0, 100)).contains("image/jpeg").contains("application/pdf");
    }

    @Test
    void aStringThatOnlyLooksLikeADataUrlIsKeptWhereNoMediaCanBe() {
        RawExchange exchange = new RawExchange();
        String text = "see data:image/png;base64,AAAA in the notes";

        stored(exchange, "{\"messages\":[{\"role\":\"user\",\"content\":\"" + text + "\"}]}");

        assertThat(JSON.writeValueAsString(sent(exchange))).contains(text);
    }

    @Test
    void redactionFailsClosedWithAPlaceholderNeverTheRawText() {
        RawExchange exchange = new RawExchange();
        String secret = "{\"messages\": [ this is not json " + B64;

        stored(exchange, secret);

        Map<?, ?> placeholder = (Map<?, ?>) sent(exchange);
        assertThat(placeholder.get("redactionFailed")).isEqualTo(true);
        assertThat(placeholder.get("bytes")).isEqualTo(secret.length());
        assertThat(placeholder.get("sha256")).isEqualTo(MediaRedactor.sha256(secret));
        assertThat(placeholder.get("reason").toString()).isNotBlank();
        assertThat(placeholder.toString()).doesNotContain(B64.substring(0, 50));
    }

    @Test
    void invalidBase64InAMediaPositionFailsClosedToo() {
        RawExchange exchange = new RawExchange();

        stored(exchange, "{\"content\":[{\"type\":\"image\",\"source\":{\"type\":\"base64\","
                + "\"media_type\":\"image/png\",\"data\":\"***not base64***\"}}]}");

        assertThat(((Map<?, ?>) sent(exchange)).get("redactionFailed")).isEqualTo(true);
    }

    @Test
    void decisionRequestsAreStoredAsTheyAreWithoutScanningForMedia() {
        RawExchange exchange = new RawExchange().withoutMedia();

        stored(exchange, "{\"type\":\"base64\",\"media_type\":\"x\",\"data\":\"AAAA\"}");

        assertThat(JSON.writeValueAsString(sent(exchange))).contains("\"data\":\"AAAA\"");
    }

    // ----- limits

    @Test
    void aBodyAboveTheLimitIsCutWithAStructuredMarker() {
        RawExchange.configure(1000);
        RawExchange exchange = new RawExchange();
        byte[] body = ("{\"text\":\"" + "a".repeat(5000) + "\"}").getBytes(StandardCharsets.UTF_8);

        exchange.begin(null).response(200, body);

        Map<String, Object> response = exchange.asResponse();
        assertThat(response.get("truncated")).isEqualTo(true);
        assertThat(response.get("originalBytes")).isEqualTo((long) body.length);
        assertThat(response.get("storedBytes")).isEqualTo(1000);
        assertThat(response.get("body")).isInstanceOf(String.class);
        assertThat(response.get("body").toString()).hasSize(1000).doesNotContain("truncated");
    }

    @Test
    void aBodyAtTheLimitIsNotMarked() {
        RawExchange.configure(1000);
        RawExchange exchange = new RawExchange();
        byte[] body = ("\"" + "a".repeat(998) + "\"").getBytes(StandardCharsets.UTF_8);

        exchange.begin(null).response(200, body);

        assertThat(exchange.asResponse()).doesNotContainKey("truncated");
    }

    @Test
    void aCutNeverSplitsAMultiByteCharacter() {
        String text = "x" + "é€😀".repeat(300);
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        for (int limit = 100; limit < 112; limit++) {
            RawExchange.configure(limit);
            RawExchange exchange = new RawExchange();

            exchange.begin(null).response(200, body);

            Map<String, Object> response = exchange.asResponse();
            String stored = (String) response.get("body");
            assertThat(stored).doesNotContain("�");
            assertThat(text).startsWith(stored);
            assertThat(response.get("storedBytes")).isEqualTo(stored.getBytes(StandardCharsets.UTF_8).length);
            assertThat((int) response.get("storedBytes")).isLessThanOrEqualTo(limit).isGreaterThan(limit - 4);
        }
    }

    @Test
    void aStreamIsCappedAndMarkedTooWithoutKeepingMoreThanTheLimit() throws IOException {
        RawExchange.configure(50);
        RawExchange exchange = new RawExchange();
        RawExchange.Attempt attempt = exchange.begin(null);
        attempt.streaming(200);
        try (OutputStream out = attempt.out()) {
            for (int i = 0; i < 10; i++) {
                out.write("data: 0123456789\n\n".getBytes(StandardCharsets.UTF_8));
            }
        }

        Map<String, Object> response = exchange.asResponse();
        assertThat(response.get("stream")).isEqualTo(true);
        assertThat(response.get("truncated")).isEqualTo(true);
        assertThat(response.get("originalBytes")).isEqualTo(180L);
        assertThat(response.get("storedBytes")).isEqualTo(50);
        assertThat(response.get("body").toString()).hasSize(50);
    }

    @Test
    void aMultiByteCharacterSplitAcrossStreamChunksIsRestored() throws IOException {
        String text = "data: {\"t\":\"héllo € 😀 end\"}\n\n";
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        for (int split = 1; split < bytes.length; split++) {
            RawExchange exchange = new RawExchange();
            RawExchange.Attempt attempt = exchange.begin(null);
            attempt.streaming(200);
            OutputStream out = attempt.out();
            out.write(bytes, 0, split);
            out.write(bytes, split, bytes.length - split);

            assertThat(exchange.asResponse().get("body")).as("split at %d", split).isEqualTo(text);
        }
    }

    @Test
    void aStreamThatEndedEarlyKeepsWhatWasReceivedAndTheError() throws IOException {
        RawExchange exchange = new RawExchange();
        RawExchange.Attempt attempt = exchange.begin(null);
        attempt.streaming(200);
        attempt.out().write("data: {\"a\":1}\n\n".getBytes(StandardCharsets.UTF_8));
        attempt.failure("IOException: unexpected end of stream");

        Map<String, Object> response = exchange.asResponse();
        assertThat(response.get("body")).isEqualTo("data: {\"a\":1}\n\n");
        assertThat(response.get("error").toString()).contains("unexpected end of stream");
    }

    // ----- bookkeeping

    @Test
    void anAttemptAfterAFailureIsARetryAndAfterASuccessANewVendorRequest() {
        RawExchange exchange = new RawExchange();
        exchange.begin("{\"n\":1}".getBytes()).response(429, "{\"e\":1}".getBytes());
        exchange.begin("{\"n\":1}".getBytes()).response(200, "{\"ok\":1}".getBytes());
        exchange.begin("{\"n\":2}".getBytes()).response(200, "{\"ok\":2}".getBytes());

        assertThat(exchange.exchanges()).hasSize(2);
        assertThat(exchange.exchanges().get(0).get("attemptCount")).isEqualTo(2);
        assertThat(exchange.requestBodies()).hasSize(2);
    }

    @Test
    void theRegistryHoldsAnExchangeOnlyWhileItIsOpen() {
        int before = RawExchange.openCount();
        RawExchange exchange = new RawExchange().open();
        assertThat(RawExchange.openCount()).isEqualTo(before + 1);
        exchange.close();
        assertThat(RawExchange.openCount()).isEqualTo(before);
    }

    // ----- text that PostgreSQL cannot store

    @Test
    void nulIsEscapedReversiblyAndALiteralLookalikeSurvives() {
        String nul = "a" + (char) 0 + "b";
        String literal = "c" + "\\" + "u0000" + "d";
        String both = nul + literal + nul;

        assertThat(PayloadText.escape(nul)).doesNotContain("\0").isEqualTo("a" + "\\" + "u0000" + "b");
        String backslashThenNul = "p\\" + (char) 0 + "q\\\\" + (char) 0 + "r\\\\\\u0000";
        for (String text : List.of(nul, literal, both, "plain", backslashThenNul, "x\\\\u0000y", "u0000", "")) {
            assertThat(PayloadText.escape(text)).doesNotContain("\0");
            assertThat(PayloadText.unescape(PayloadText.escape(text))).isEqualTo(text);
        }
    }
}
