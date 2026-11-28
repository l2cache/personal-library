package com.personallibrary.model.internal;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Turns the JSON body of a vendor request into what the call log keeps: the same JSON, with every inline media part
 * replaced by a descriptor so megabytes of base64 never reach the table. Only the media positions of the vendor
 * schemas are touched (not every string that looks like a data URL), wherever they occur, tool results included:
 *
 * <ul>
 * <li>Anthropic: a content source {@code {"type":"base64","media_type":..,"data":..}} (image or document);
 * <li>OpenAI chat: {@code image_url} parts, {@code file} parts ({@code file_data}) and {@code input_audio} parts;
 * <li>OpenAI responses: {@code input_image} and {@code input_file} parts.
 * </ul>
 *
 * Redaction fails closed: a body that cannot be parsed or redacted is stored as a placeholder (size, SHA-256 and the
 * reason), never as its raw text.
 */
final class MediaRedactor {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final Map<String, String> sources;

    /** @param sources SHA-256 of an attachment's bytes to where it came from */
    MediaRedactor(Map<String, String> sources) {
        this.sources = sources;
    }

    /** The redacted body as plain maps and lists, or the placeholder when that is not possible. */
    Object redact(byte[] body) {
        try {
            JsonNode tree = JSON.readTree(body);
            if (tree == null || tree.isMissingNode()) {
                return placeholder(body, "the body is empty");
            }
            return JSON.convertValue(walk(tree), Object.class);
        } catch (RuntimeException e) {
            return placeholder(body, e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    static Map<String, Object> placeholder(byte[] body, String reason) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("redactionFailed", true);
        p.put("bytes", body.length);
        p.put("sha256", sha256(body));
        p.put("reason", reason);
        return p;
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String sha256(String text) {
        return sha256(text.getBytes(StandardCharsets.UTF_8));
    }

    private JsonNode walk(JsonNode node) {
        if (node instanceof ObjectNode object) {
            String type = object.path("type").asString("");
            switch (type) {
                case "base64" -> {
                    if (object.path("data").isString() && object.path("media_type").isString()) {
                        return descriptor(object.get("media_type").asString(), object.get("data").asString());
                    }
                }
                case "image_url" -> replaceUrl(object, "image_url");
                case "input_image" -> replaceUrl(object, "image_url");
                case "file" -> {
                    if (object.path("file") instanceof ObjectNode file) {
                        replaceData(file, "file_data", null);
                    }
                }
                case "input_file" -> replaceData(object, "file_data", null);
                case "input_audio" -> {
                    if (object.path("input_audio") instanceof ObjectNode audio) {
                        replaceData(audio, "data", "audio/" + audio.path("format").asString("unknown"));
                    }
                }
                default -> {
                }
            }
            for (String name : List.copyOf(object.propertyNames())) {
                JsonNode child = object.get(name);
                JsonNode replaced = walk(child);
                if (replaced != child) {
                    object.set(name, replaced);
                }
            }
            return object;
        }
        if (node instanceof ArrayNode array) {
            for (int i = 0; i < array.size(); i++) {
                JsonNode child = array.get(i);
                JsonNode replaced = walk(child);
                if (replaced != child) {
                    array.set(i, replaced);
                }
            }
        }
        return node;
    }

    /** {@code image_url} is a URL string (responses) or an object with {@code url} (chat). */
    private void replaceUrl(ObjectNode part, String field) {
        JsonNode value = part.get(field);
        if (value != null && value.isString()) {
            part.set(field, fromDataUrl(value.asString(), value));
        } else if (value instanceof ObjectNode inner) {
            replaceData(inner, "url", null);
        }
    }

    private void replaceData(ObjectNode holder, String field, String defaultMediaType) {
        JsonNode value = holder.get(field);
        if (value != null && value.isString()) {
            String text = value.asString();
            JsonNode replaced = text.startsWith("data:") ? fromDataUrl(text, value)
                    : defaultMediaType != null || !text.contains("://")
                            ? descriptor(defaultMediaType == null ? "unknown" : defaultMediaType, text) : value;
            holder.set(field, replaced);
        }
    }

    /** A {@code data:<type>;base64,<payload>} URL becomes a descriptor; any other URL is kept. */
    private JsonNode fromDataUrl(String url, JsonNode original) {
        int marker = url.indexOf(";base64,");
        if (url.startsWith("data:") && marker > 0) {
            return descriptor(url.substring(5, marker), url.substring(marker + 8));
        }
        return original;
    }

    private JsonNode descriptor(String mediaType, String base64) {
        ObjectNode d = JSON.createObjectNode();
        d.put("redacted", "media");
        d.put("mediaType", mediaType);
        byte[] decoded = Base64.getDecoder().decode(base64);
        String sha = sha256(decoded);
        d.put("bytes", decoded.length);
        d.put("sha256", sha);
        String source = sources.get(sha);
        if (source != null) {
            d.put("source", source);
        }
        return d;
    }
}
