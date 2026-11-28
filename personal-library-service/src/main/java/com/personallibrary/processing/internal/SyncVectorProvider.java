package com.personallibrary.processing.internal;

import java.util.List;

import com.personallibrary.model.CallContext;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.processing.EmbeddingSpace;
import com.personallibrary.processing.StageContext;

import org.springframework.stereotype.Component;

/** Obtains vectors with one online request per batch; the call log names the chunks of every request. */
@Component
class SyncVectorProvider implements VectorProvider {

    static final String PURPOSE = "EMBED_CHUNKS";

    private final EmbeddingGateway gateway;

    SyncVectorProvider(EmbeddingGateway gateway) {
        this.gateway = gateway;
    }

    @Override
    public Vectors obtain(StageContext context, EmbeddingSpace space, List<Item> items) {
        EmbeddingGateway.Call call = new EmbeddingGateway.Call(space.vendor(), space.model(),
                items.stream().map(i -> i.text().strip()).toList(), EmbeddingGateway.Purpose.DOCUMENT,
                CallContext.of(PURPOSE).forBook(context.bookId().value()))
                .withReferences(items.stream().map(i -> "chunk:" + i.chunkId()).toList());
        EmbeddingGateway.Result result = gateway.embed(call);
        if (result.vectors().size() != items.size()) {
            throw new IllegalStateException("The vendor answered " + result.vectors().size() + " vectors for "
                    + items.size() + " texts");
        }
        if (result.dimensions() != space.dimensions()) {
            throw new IllegalStateException("The vendor answered vectors of " + result.dimensions()
                    + " dimensions for the space " + space.key() + " of " + space.dimensions());
        }
        Integer tokens = result.usage() == null ? null : result.usage().input();
        return new Vectors(result.vectors(), tokens == null ? 0 : tokens, result.callId());
    }
}
