package com.personallibrary.model;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/**
 * What the call log keeps of the vendors' HTTP traffic ({@code personal-library.models.raw-capture}).
 *
 * @param maxBody                 the most bytes stored of one response body (also of one raw event stream), for every
 *                                role; a longer body is cut on a character boundary and marked {@code truncated}
 * @param storeEmbeddingPayloads store embedding inputs and vectors, and the documents of rerank calls, verbatim instead of
 *                                as descriptors (debugging only; it multiplies the size of the call log)
 */
@ConfigurationProperties("personal-library.models.raw-capture")
public record RawCaptureProperties(@DefaultValue("16MB") DataSize maxBody,
        @DefaultValue("false") boolean storeEmbeddingPayloads) {
}
