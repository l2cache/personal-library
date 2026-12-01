package com.personallibrary.conversation.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.catalog.ExcerptPolicies;
import com.personallibrary.conversation.Citation;
import com.personallibrary.conversation.GroundedEvidence;
import com.personallibrary.conversation.ModelSelection;
import com.personallibrary.model.CallContext;
import com.personallibrary.model.ModelOverride;
import com.personallibrary.retrieval.FoundPassage;

import org.springframework.stereotype.Component;

/** {@link GroundedEvidence} on the parts the answers use: the claim check, the citation builder and the store. */
@Component
class DefaultGroundedEvidence implements GroundedEvidence {

    private final ClaimSupport claims;
    private final CitationBuilder citations;
    private final ConversationStore store;
    private final ExcerptPolicies excerptPolicies;
    private final ModelSelections models;

    DefaultGroundedEvidence(ClaimSupport claims, CitationBuilder citations, ConversationStore store,
            ExcerptPolicies excerptPolicies, ModelSelections models) {
        this.claims = claims;
        this.citations = citations;
        this.store = store;
        this.excerptPolicies = excerptPolicies;
        this.models = models;
    }

    @Override
    public List<Map<String, Object>> promptPassages(List<Passage> passages) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (Passage p : passages) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("label", p.label());
            item.put("title", p.passage().book().title());
            item.put("header", AnswerComposer.header(p.passage()));
            item.put("text", shown(p));
            items.add(item);
        }
        return items;
    }

    @Override
    public Verdicts check(List<Claim> claimList, List<Passage> passages, CallContext context) {
        List<Map<String, Object>> given = new ArrayList<>();
        for (Passage p : passages) {
            given.add(Map.of("label", p.label(), "header", AnswerComposer.header(p.passage()), "text", shown(p)));
        }
        ClaimSupport.ItemResult result = claims.checkItems(claimList.stream()
                .map(c -> new ClaimSupport.ClaimItem(c.id(), c.text(), c.labels())).toList(), given, context);
        return new Verdicts(result.ran(), result.checked(), new LinkedHashSet<>(result.unsupported().keySet()),
                new LinkedHashSet<>(result.unchecked()), result.reason());
    }

    @Override
    public List<Citation> cite(UUID discoveryRunId, List<Cited> cited, List<Passage> passages) {
        Map<String, FoundPassage> byLabel = new LinkedHashMap<>();
        passages.forEach(p -> byLabel.put(p.label(), p.passage()));
        List<ParsedAnswer.Marker> markers = new ArrayList<>();
        List<ParsedAnswer.AnswerSentence> sentences = new ArrayList<>();
        for (Cited c : cited) {
            if (!byLabel.containsKey(c.label())) {
                continue;
            }
            int index = sentences.size();
            String claim = c.claim() == null ? "" : c.claim().strip();
            sentences.add(new ParsedAnswer.AnswerSentence(index, 0, claim.length(), claim, claim, List.of(c.label()),
                    false, false));
            markers.add(new ParsedAnswer.Marker(index + 1, c.label(), -1, index));
        }
        ParsedAnswer answer = new ParsedAnswer("", markers, sentences, List.of());
        List<UUID> books = byLabel.values().stream().map(p -> p.book().id()).distinct().toList();
        List<Citation> made = citations.build(null, answer, byLabel, excerptPolicies.of(books));
        store.insertCitations(discoveryRunId, made);
        return made;
    }

    @Override
    public List<Citation> citationsOf(UUID discoveryRunId) {
        return store.runCitations(discoveryRunId);
    }

    @Override
    public ModelOverride override(ModelSelection selection, String promptId) {
        models.validate(selection);
        return models.apply(selection, promptId).override();
    }

    private static String shown(Passage p) {
        return new AnswerComposer.Labelled(p.label(), p.passage()).shownText();
    }
}
