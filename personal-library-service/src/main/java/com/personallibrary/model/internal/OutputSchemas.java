package com.personallibrary.model.internal;

import java.util.List;
import java.util.Map;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Output schemas that depend on the request. A property of the schema file marked {@code "x-enum-from": "<name>"} takes
 * the values given under that name by the caller as its {@code enum}; the mark itself never reaches a vendor.
 */
final class OutputSchemas {

    static final String MARK = "x-enum-from";

    private OutputSchemas() {
    }

    /**
     * @return the schema with every marked property resolved; a marked property whose name has no values stays a plain
     *         property (without enum). A schema without a mark is returned as it is.
     */
    static String withEnums(JsonMapper json, String schema, Map<String, List<String>> values) {
        if (!schema.contains(MARK)) {
            return schema;
        }
        JsonNode root = json.readTree(schema);
        resolve(root, values);
        return json.writeValueAsString(root);
    }

    private static void resolve(JsonNode node, Map<String, List<String>> values) {
        if (node instanceof ObjectNode object) {
            JsonNode mark = object.get(MARK);
            if (mark != null) {
                object.remove(MARK);
                List<String> allowed = values.get(mark.asString(""));
                if (allowed != null && !allowed.isEmpty()) {
                    ArrayNode array = object.putArray("enum");
                    allowed.forEach(array::add);
                }
            }
            object.forEach(child -> resolve(child, values));
        } else if (node instanceof ArrayNode array) {
            array.forEach(child -> resolve(child, values));
        }
    }
}
