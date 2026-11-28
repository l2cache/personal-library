package com.personallibrary.model.internal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;

import com.personallibrary.model.ModelException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The small HTTP client of the batch adapters: one vendor host, fixed headers (the API key goes to this host only),
 * JSON in and out, and a translation of HTTP failures into {@link ModelException}s the gateway understands:
 * 401/403 {@code VENDOR_AUTH_FAILED}, 429 {@code VENDOR_RATE_LIMITED}, 404 {@code BATCH_NOT_FOUND}, other 4xx
 * {@code MODEL_REQUEST_REJECTED} (the vendor did not accept the request), 5xx and I/O errors {@code MODEL_CALL_FAILED}
 * (the request may or may not have been processed). It does not retry: the poller's own schedule is the retry.
 */
final class BatchHttp {

    static final JsonMapper JSON = JsonMapper.builder().build();

    private final String vendor;
    private final String baseUrl;
    private final Map<String, String> headers;
    private final Duration timeout;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    BatchHttp(String vendor, String baseUrl, Map<String, String> headers, Duration timeout) {
        this.vendor = vendor;
        this.baseUrl = baseUrl.replaceAll("/+$", "");
        this.headers = headers;
        this.timeout = timeout;
    }

    JsonNode json(String method, String path, Object body) {
        byte[] payload = body == null ? null : JSON.writeValueAsBytes(body);
        HttpRequest.Builder request = builder(path).header("Content-Type", "application/json");
        request.method(method, payload == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofByteArray(payload));
        byte[] reply = send(request.build());
        try {
            return JSON.readTree(reply);
        } catch (RuntimeException e) {
            throw new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_CALL_FAILED",
                    vendor + " answered a body that is not JSON");
        }
    }

    byte[] bytes(String path) {
        return send(builder(path).GET().build());
    }

    /** {@code POST} of a file as {@code multipart/form-data} with one text field {@code purpose}. */
    JsonNode upload(String path, String purpose, String fileName, byte[] content) {
        String boundary = "pl-" + UUID.randomUUID();
        ByteArrayOutputStream out = new ByteArrayOutputStream(content.length + 512);
        try {
            out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"purpose\"\r\n\r\n" + purpose
                    + "\r\n--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\""
                    + fileName + "\"\r\nContent-Type: application/jsonl\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            out.write(content);
            out.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        HttpRequest request = builder(path).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray())).build();
        try {
            return JSON.readTree(send(request));
        } catch (RuntimeException e) {
            if (e instanceof ModelException) {
                throw e;
            }
            throw new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_CALL_FAILED",
                    vendor + " answered a body that is not JSON");
        }
    }

    private HttpRequest.Builder builder(String path) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(path.startsWith("http") ? path : baseUrl + path))
                .timeout(timeout);
        headers.forEach(builder::header);
        return builder;
    }

    private byte[] send(HttpRequest request) {
        HttpResponse<byte[]> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        } catch (IOException e) {
            throw new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_CALL_FAILED",
                    "The " + vendor + " batch request failed: " + e.getClass().getSimpleName() + ": " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_CALL_FAILED",
                    "The " + vendor + " batch request was interrupted");
        }
        int status = response.statusCode();
        if (status / 100 == 2) {
            return response.body();
        }
        String detail = detail(response.body());
        throw switch (status) {
            case 401, 403 -> new ModelException(HttpStatus.BAD_GATEWAY, "VENDOR_AUTH_FAILED",
                    vendor + " rejected the API key (HTTP " + status + ")");
            case 429 -> new ModelException(HttpStatus.SERVICE_UNAVAILABLE, "VENDOR_RATE_LIMITED",
                    "The " + vendor + " rate limit was hit (HTTP 429)" + detail);
            case 404 -> new ModelException(HttpStatus.NOT_FOUND, "BATCH_NOT_FOUND",
                    vendor + " does not know this batch or file (HTTP 404)" + detail);
            default -> status >= 500
                    ? new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_CALL_FAILED",
                            vendor + " answered HTTP " + status + detail)
                    : new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_REQUEST_REJECTED",
                            vendor + " answered HTTP " + status + detail);
        };
    }

    private static String detail(byte[] body) {
        try {
            JsonNode node = JSON.readTree(body);
            String message = node.path("error").path("message").asString("");
            if (message.isEmpty()) {
                message = node.path("detail").asString("");
            }
            return message.isEmpty() ? "" : ": " + message;
        } catch (RuntimeException e) {
            return "";
        }
    }
}
