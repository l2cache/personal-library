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
    /**
     * The largest answer body read into memory by default; a larger one is {@code BATCH_RESPONSE_TOO_LARGE}. The
     * limit in force is also at most an eighth of the heap, so reading (and parsing, which copies) cannot exhaust it.
     */
    static final long DEFAULT_MAX_BODY_BYTES = 64L * 1024 * 1024;

    private long maxBodyBytes;
    private boolean plainHttpHops; // tests only: lets a followed redirect go to a plain-http address
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    BatchHttp(String vendor, String baseUrl, Map<String, String> headers, Duration timeout) {
        this(vendor, baseUrl, headers, timeout, DEFAULT_MAX_BODY_BYTES);
    }

    BatchHttp(String vendor, String baseUrl, Map<String, String> headers, Duration timeout, long maxBodyBytes) {
        this.maxBodyBytes = safeCap(maxBodyBytes, Runtime.getRuntime().maxMemory());
        this.vendor = vendor;
        this.baseUrl = baseUrl.replaceAll("/+$", "");
        this.headers = headers;
        this.timeout = timeout;
    }

    /** The configured cap, never more than an eighth of the heap. */
    static long safeCap(long configured, long maxMemory) {
        return Math.max(1, Math.min(configured, maxMemory / 8));
    }

    /** Tests only. */
    BatchHttp limitBody(long bytes) {
        this.maxBodyBytes = bytes;
        return this;
    }

    /** Tests only: production follows a redirect to https or the same origin and nothing else. */
    BatchHttp allowPlainHttpHops() {
        this.plainHttpHops = true;
        return this;
    }

    /**
     * A 403 or 404 on the call that creates a batch (upload of the input file, creation of the batch) means that the
     * vendor does not take batch requests from this account (Voyage's batch API is a public preview): reported as
     * {@code BATCH_NOT_AVAILABLE}, which the stage turns into a decision for the owner. Anything else is returned as is.
     */
    static ModelException refusal(String vendor, String what, ModelException e) {
        if (!"VENDOR_FORBIDDEN".equals(e.code()) && !"BATCH_NOT_FOUND".equals(e.code())) {
            return e;
        }
        String name = switch (vendor) {
            case "openai" -> "OpenAI";
            case "voyage" -> "Voyage";
            case "anthropic" -> "Anthropic";
            default -> vendor;
        };
        String http = "VENDOR_FORBIDDEN".equals(e.code()) ? "403" : "404";
        return new ModelException(HttpStatus.BAD_GATEWAY, "BATCH_NOT_AVAILABLE", name
                + " did not accept a batch request (HTTP " + http + "). Batch " + what
                + " may not be enabled for this account, or the key is wrong.");
    }

    JsonNode json(String method, String path, Object body) {
        byte[] payload = body == null ? null : JSON.writeValueAsBytes(body);
        HttpRequest.Builder request = builder(path);
        if (payload != null) { // a request without a body states no content type
            request.header("Content-Type", "application/json");
        }
        request.method(method, payload == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofByteArray(payload));
        byte[] reply = send(request.build(), false);
        try {
            return JSON.readTree(reply);
        } catch (RuntimeException e) {
            throw new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_CALL_FAILED",
                    vendor + " answered a body that is not JSON");
        }
    }

    /** A file download: a redirect is followed under {@link #send(HttpRequest, boolean)}'s rules. */
    byte[] bytes(String path) {
        return send(builder(path).GET().build(), true);
    }

    /**
     * The first non-blank line of a text resource, read from the stream without downloading the rest (the connection
     * is closed after the line); null when it is empty.
     */
    String firstLine(String path) {
        HttpResponse<java.io.InputStream> response;
        try {
            response = http.send(builder(path).GET().build(), HttpResponse.BodyHandlers.ofInputStream());
        } catch (IOException e) {
            throw new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_CALL_FAILED",
                    "The " + vendor + " batch request failed: " + e.getClass().getSimpleName() + ": " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_CALL_FAILED",
                    "The " + vendor + " batch request was interrupted");
        }
        try (java.io.InputStream in = response.body()) {
            if (response.statusCode() / 100 == 3) {
                throw redirected(response);
            }
            if (response.statusCode() / 100 != 2) {
                throw error(response.statusCode(), in.readNBytes(8192));
            }
            java.io.BufferedReader reader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.isBlank()) {
                    return line;
                }
            }
            return null;
        } catch (IOException e) {
            throw new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_CALL_FAILED",
                    "The " + vendor + " batch request failed: " + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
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
            return JSON.readTree(send(request, false));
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

    /**
     * Sends the request. The client never follows a redirect by itself (the API key must go only to the vendor's own
     * https host). A redirect is an error naming the status and the target's scheme and host, except for a file download
     * ({@code download}), where up to {@link #MAX_REDIRECTS} are followed, and only to an https address or to the same
     * origin; the headers (the key) go along only when the target has the same origin as the request.
     */
    private byte[] send(HttpRequest request, boolean download) {
        boolean keyed = true; // the headers go along only while every hop stayed on the vendor's origin
        for (int hop = 0;; hop++) {
            HttpResponse<?> response;
            byte[] body;
            try {
                HttpResponse<java.io.InputStream> streamed = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
                try (java.io.InputStream in = streamed.body()) {
                    body = in.readNBytes((int) Math.min(Integer.MAX_VALUE - 8, maxBodyBytes + 1));
                }
                if (body.length > maxBodyBytes) {
                    throw new ModelException(HttpStatus.BAD_GATEWAY, "BATCH_RESPONSE_TOO_LARGE", vendor
                            + " answered more than " + maxBodyBytes / (1024 * 1024)
                            + " MB; the answer was not read");
                }
                response = streamed;
            } catch (IOException e) {
                throw new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_CALL_FAILED", "The " + vendor
                        + " batch request failed: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_CALL_FAILED",
                        "The " + vendor + " batch request was interrupted");
            }
            int status = response.statusCode();
            if (status / 100 == 2) {
                return body;
            }
            if (status / 100 != 3) {
                throw error(status, body);
            }
            URI target = target(request.uri(), response);
            if (!download || target == null || hop >= MAX_REDIRECTS || !followable(request.uri(), target)) {
                throw redirected(response);
            }
            HttpRequest.Builder next = HttpRequest.newBuilder(target).timeout(timeout).GET();
            keyed &= sameOrigin(request.uri(), target);
            if (keyed) {
                headers.forEach(next::header);
            }
            request = next.build();
        }
    }

    private static final int MAX_REDIRECTS = 3;

    private static URI target(URI from, HttpResponse<?> response) {
        try {
            return response.headers().firstValue("location").map(from::resolve).orElse(null);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static boolean sameOrigin(URI a, URI b) {
        return a.getScheme().equalsIgnoreCase(b.getScheme()) && a.getHost().equalsIgnoreCase(b.getHost())
                && a.getPort() == b.getPort();
    }

    private boolean followable(URI from, URI target) {
        return target.getHost() != null && ("https".equalsIgnoreCase(target.getScheme()) || sameOrigin(from, target)
                || plainHttpHops && "http".equalsIgnoreCase(target.getScheme()));
    }

    /** A redirect that was not followed: the status and where it pointed (scheme and host only, no path or query). */
    private ModelException redirected(HttpResponse<?> response) {
        URI target = target(response.request().uri(), response);
        String where = target == null || target.getHost() == null ? "no usable location"
                : "to " + target.getScheme() + "://" + target.getHost();
        return new ModelException(HttpStatus.BAD_GATEWAY, "VENDOR_REDIRECT_REFUSED", vendor + " answered HTTP "
                + response.statusCode() + " redirecting " + where + "; not followed (the API key goes only to the "
                + "vendor's own https host)");
    }

    private ModelException error(int status, byte[] body) {
        String detail = detail(body);
        return switch (status) {
            case 401 -> new ModelException(HttpStatus.BAD_GATEWAY, "VENDOR_AUTH_FAILED",
                    vendor + " rejected the API key (HTTP 401)");
            case 403 -> new ModelException(HttpStatus.BAD_GATEWAY, "VENDOR_FORBIDDEN",
                    vendor + " refused the request (HTTP 403)" + detail);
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
