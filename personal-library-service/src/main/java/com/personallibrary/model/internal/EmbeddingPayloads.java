package com.personallibrary.model.internal;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.personallibrary.model.EmbeddingGateway;

/**
 * What an embedding call row keeps of its texts and vectors. A library embeds every chunk, so storing both verbatim
 * would duplicate the chunk and embedding tables inside the call log many times over. The row records the exchange
 * with each input that has a reference reduced to {@code {chars, sha256, ref}}, each input without one (an ad-hoc
 * text such as a search query) verbatim, and each vector reduced to {@code {dimensions, sha256}}. Everything else
 * (model, usage, ids, status, attempts, errors) stays as it was. {@code store-embedding-payloads} keeps it all.
 */
final class EmbeddingPayloads {

    private EmbeddingPayloads() {
    }

    /** One input as the call log shows it. */
    static Object input(String text, String reference) {
        if (reference == null) {
            return text;
        }
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("chars", text.codePointCount(0, text.length()));
        d.put("sha256", MediaRedactor.sha256(text));
        d.put("ref", reference);
        return d;
    }

    static List<Object> inputs(EmbeddingGateway.Call call) {
        List<Object> inputs = new ArrayList<>();
        for (int i = 0; i < call.texts().size(); i++) {
            inputs.add(input(call.texts().get(i), call.reference(i)));
        }
        return inputs;
    }

    /** The vendor-exchange map ({@code exchanges}, {@code vendorRequests}) with texts and vectors reduced. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> compact(Map<String, Object> raw, EmbeddingGateway.Call call) {
        if (raw == null) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>(raw);
        if (raw.get(LlmCallEntry.VENDOR_REQUESTS) instanceof List<?> requests) {
            List<Object> compacted = new ArrayList<>();
            for (Object request : requests) {
                if (request instanceof Map<?, ?> body && body.get("input") != null) {
                    Map<String, Object> copy = new LinkedHashMap<>((Map<String, Object>) body);
                    Object input = body.get("input");
                    List<?> list = input instanceof List<?> l ? l : List.of(input);
                    List<Object> reduced = new ArrayList<>();
                    for (int i = 0; i < list.size(); i++) {
                        reduced.add(list.get(i) instanceof String text && i < call.texts().size()
                                ? input(text, call.reference(i)) : list.get(i));
                    }
                    copy.put("input", reduced);
                    compacted.add(copy);
                } else {
                    compacted.add(request);
                }
            }
            out.put(LlmCallEntry.VENDOR_REQUESTS, compacted);
        }
        if (raw.get("exchanges") instanceof List<?> exchanges) {
            List<Object> reduced = new ArrayList<>();
            for (Object exchange : exchanges) {
                reduced.add(exchange instanceof Map<?, ?> e ? exchange((Map<String, Object>) e) : exchange);
            }
            out.put("exchanges", reduced);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> exchange(Map<String, Object> exchange) {
        Map<String, Object> copy = new LinkedHashMap<>(exchange);
        if (exchange.get("body") instanceof Map<?, ?> body && body.get("data") instanceof List<?> data) {
            Map<String, Object> bodyCopy = new LinkedHashMap<>((Map<String, Object>) body);
            List<Object> items = new ArrayList<>();
            for (Object item : data) {
                if (item instanceof Map<?, ?> m && m.get("embedding") != null) {
                    Map<String, Object> itemCopy = new LinkedHashMap<>((Map<String, Object>) m);
                    itemCopy.put("embedding", vector(m.get("embedding")));
                    items.add(itemCopy);
                } else {
                    items.add(item);
                }
            }
            bodyCopy.put("data", items);
            copy.put("body", bodyCopy);
        }
        return copy;
    }

    /**
     * {@code {dimensions, sha256}} of a vector; the hash is over the vector as big-endian 32-bit floats. A vector the
     * vendor sent encoded as a string (base64) is hashed as its text, with its length in {@code chars}.
     */
    private static Object vector(Object embedding) {
        Map<String, Object> d = new LinkedHashMap<>();
        if (embedding instanceof List<?> numbers) {
            ByteBuffer bytes = ByteBuffer.allocate(numbers.size() * Float.BYTES);
            for (Object n : numbers) {
                bytes.putFloat(((Number) n).floatValue());
            }
            d.put("dimensions", numbers.size());
            d.put("sha256", MediaRedactor.sha256(bytes.array()));
        } else {
            String text = String.valueOf(embedding);
            d.put("chars", text.length());
            d.put("sha256", MediaRedactor.sha256(text.getBytes(StandardCharsets.UTF_8)));
        }
        return d;
    }
}
