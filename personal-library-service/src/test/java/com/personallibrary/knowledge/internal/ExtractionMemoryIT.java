package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import com.personallibrary.processing.BookIndex;
import com.personallibrary.processing.BookIndex.PlacedChunk;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.mockito.invocation.Invocation;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * EXTRACT_KNOWLEDGE keeps memory bounded by a constant: the text of the book is never loaded as a whole, the text of one
 * part's chunks is read just before that part's call, and a part with a stored answer reads none.
 */
class ExtractionMemoryIT extends AbstractKnowledgeIT {

    @MockitoSpyBean
    BookIndex index;

    private List<Invocation> calls(String method) {
        return Mockito.mockingDetails(index).getInvocations().stream()
                .filter(i -> i.getMethod().getName().equals(method)).toList();
    }

    @Test
    void theTextOfOnePartAtATimeIsReadAndNoneForAPartThatHasItsAnswer() throws Exception {
        String[] chunks = new String[8];
        for (int i = 0; i < chunks.length; i++) {
            chunks[i] = prose(12_000, "aggregates") + " Part number " + i + ".";
        }
        UUID book = book("Memory Book " + System.nanoTime(), null, chapter("Everything", chunks));
        Mockito.clearInvocations(index);
        List<List<PlacedChunk>> texts = new java.util.concurrent.CopyOnWriteArrayList<>();
        Mockito.doAnswer(call -> {
            @SuppressWarnings("unchecked")
            List<PlacedChunk> got = (List<PlacedChunk>) call.callRealMethod();
            if (java.util.Arrays.stream(Thread.currentThread().getStackTrace())
                    .anyMatch(f -> f.getClassName().endsWith("ExtractKnowledgeStage"))) {
                texts.add(got); // the other knowledge stages read chunks too; only this stage is measured
            }
            return got;
        }).when(index).chunksByIds(Mockito.any(), Mockito.any());

        engine.runUntilIdle();

        assertThat(stageStatus(book, "EXTRACT_KNOWLEDGE")).isEqualTo("DONE");
        assertThat(knowledge.extractRequests.get()).isEqualTo(chunks.length);
        assertThat(calls("contentChunks")).as("the text of the whole book is never loaded").isEmpty();
        assertThat(texts).as("one read of text per part").hasSize(chunks.length);
        for (List<PlacedChunk> got : texts) {
            assertThat(got).hasSize(1);
            assertThat(got.stream().mapToInt(c -> c.text().length()).sum()).isLessThanOrEqualTo(KnowledgeRules.PART_CHARS);
        }

        Mockito.clearInvocations(index);
        start(book);
        engine.runUntilIdle();

        assertThat(knowledge.extractRequests.get()).as("answers reused").isEqualTo(chunks.length);
        assertThat(texts).as("a part with its answer reads no text").hasSize(chunks.length);
        assertThat(calls("contentChunks")).isEmpty();
    }
}
