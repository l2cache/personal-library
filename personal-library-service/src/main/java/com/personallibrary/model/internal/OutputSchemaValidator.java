package com.personallibrary.model.internal;

import java.util.List;

import com.networknt.schema.Error;
import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;

/** Checks a model's JSON answer against the JSON schema its prompt declares ({@code output-schema}). */
final class OutputSchemaValidator {

    private OutputSchemaValidator() {
    }

    /**
     * @return one message per violation; empty when {@code answer} is valid JSON that satisfies {@code schemaJson}
     */
    static List<String> violations(String schemaJson, String answer) {
        Schema schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(schemaJson);
        List<Error> errors = schema.validate(answer, InputFormat.JSON);
        return errors.stream().map(Error::getMessage).toList();
    }
}
