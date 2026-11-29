package com.personallibrary.conversation.internal;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.personallibrary.conversation.Comparison;
import com.personallibrary.conversation.Comparison.ItemCategory;
import com.personallibrary.conversation.Comparison.ItemDropReason;
import com.personallibrary.conversation.Comparison.ComparedDroppedItem;
import com.personallibrary.conversation.Comparison.ComparedItem;
import com.personallibrary.shared.TextFolding;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The checks of a comparison that need no model, applied to what the model returned (JSON that already satisfies the
 * output schema):
 *
 * <ul>
 *   <li>every item belongs to one author of the comparison, and cites only passages of that author's books: a label of
 *       another author's book (or no known label) is removed from the item, and an item left without a label of its own
 *       author is dropped and listed ({@code NO_OWN_CITATION}). It is never moved to the author whose passage it cites:
 *       the model attributed the claim to the first, and nothing says the second holds it;</li>
 *   <li>an item without text or for an author that is not in the comparison is dropped ({@code INVALID}); a category holds
 *       at most {@value #MAX_ITEMS_FIRST} items of one author (fewer on a second try), the rest is dropped
 *       ({@code OVER_LIMIT}); a text that repeats another item of the same author and category is ignored;</li>
 *   <li>a proposed disagreement must name two items by their ids, of two different authors; others are counted as
 *       malformed, and those beyond {@value #MAX_PROPOSALS} are counted as over the limit.</li>
 * </ul>
 *
 * Items get the ids {@code A1.d1}, {@code A1.a2}, {@code A1.l1}, {@code A1.p3}; the model's own ids are only used to read the
 * proposals.
 */
final class CompareResultValidator {

    static final int MAX_ITEMS_FIRST = 5;
    static final int MAX_PROPOSALS = 6;
    static final int MAX_TEXT_CHARS = 600;
    static final int MAX_TERM_CHARS = 120;
    static final int MAX_TOPIC_CHARS = 200;
    static final int MAX_NOTE_CHARS = 400;

    /** @param topic the model's name of what it compared; the proposal's ids are those of {@link Validated#items} */
    record Proposal(String topic, String summary, String leftId, String rightId) {
    }

    /**
     * @param items          by author key, then category, in the order the model wrote them
     * @param foreignRemoved labels removed from items because they belong to another author's books or to no passage
     */
    record Validated(String topic, Comparison.ComparisonTopicRelation relation, String note,
            Map<String, Map<ItemCategory, List<ComparedItem>>> items, List<Proposal> proposals, List<ComparedDroppedItem> dropped,
            int foreignRemoved, int overLimit, int malformedProposals, int proposalsOverLimit) {
    }

    private CompareResultValidator() {
    }

    /**
     * @param labelOwner label of a passage to the key of the author whose book it is from
     * @param authors    the keys of the authors that have passages, which the model was told to write about
     * @param maxItems   most items of one category of one author
     */
    static Validated validate(JsonMapper json, String modelJson, Map<String, String> labelOwner, Set<String> authors,
            int maxItems) {
        JsonNode root = json.readTree(modelJson);
        Map<String, Map<ItemCategory, List<ComparedItem>>> items = new LinkedHashMap<>();
        for (String key : authors) {
            items.put(key, new EnumMap<>(ItemCategory.class));
            for (ItemCategory c : ItemCategory.values()) {
                items.get(key).put(c, new ArrayList<>());
            }
        }
        List<ComparedDroppedItem> dropped = new ArrayList<>();
        Map<String, String> assigned = new HashMap<>(); // the model's item id to ours, first wins
        Map<String, Set<String>> seenText = new HashMap<>();
        int foreign = 0;
        int overLimit = 0;
        Map<String, String> byUpper = new HashMap<>();
        authors.forEach(a -> byUpper.put(a.toUpperCase(Locale.ROOT), a));

        for (JsonNode author : root.path("authors")) {
            String key = byUpper.get(author.path("author").asString("").strip().toUpperCase(Locale.ROOT));
            for (ItemCategory category : ItemCategory.values()) {
                for (JsonNode node : author.path(field(category))) {
                    String text = clean(node.path("text").asString(""), MAX_TEXT_CHARS);
                    List<String> written = labelsOf(node.path("labels"));
                    if (key == null || text.isEmpty()) {
                        dropped.add(new ComparedDroppedItem(key, category, text, written, ItemDropReason.INVALID));
                        continue;
                    }
                    List<String> own = new ArrayList<>();
                    for (String label : written) {
                        if (key.equals(labelOwner.get(label))) {
                            own.add(label);
                        } else {
                            foreign++;
                        }
                    }
                    if (own.isEmpty()) {
                        dropped.add(new ComparedDroppedItem(key, category, text, written, ItemDropReason.NO_OWN_CITATION));
                        continue;
                    }
                    if (!seenText.computeIfAbsent(key + category, k -> new HashSet<>()).add(sameText(text))) {
                        continue;
                    }
                    List<ComparedItem> list = items.get(key).get(category);
                    if (list.size() >= maxItems) {
                        overLimit++;
                        dropped.add(new ComparedDroppedItem(key, category, text, written, ItemDropReason.OVER_LIMIT));
                        continue;
                    }
                    String id = key + "." + prefix(category) + (list.size() + 1);
                    String term = category == ItemCategory.DEFINITION && node.path("term").isString()
                            ? clean(node.path("term").asString(""), MAX_TERM_CHARS) : "";
                    list.add(new ComparedItem(id, term.isEmpty() ? null : term, text, List.copyOf(new LinkedHashSet<>(own)),
                            List.of(), Comparison.ItemSupport.NOT_CHECKED, null));
                    String modelId = node.path("id").asString("").strip();
                    if (!modelId.isEmpty()) {
                        assigned.putIfAbsent(modelId, id);
                    }
                }
            }
        }

        List<Proposal> proposals = new ArrayList<>();
        int malformed = 0;
        int over = 0;
        for (JsonNode node : root.path("disagreements")) {
            String left = assigned.get(node.path("left").asString("").strip());
            String right = assigned.get(node.path("right").asString("").strip());
            if (left == null || right == null || ownerOf(left).equals(ownerOf(right))) {
                malformed++;
            } else if (proposals.size() >= MAX_PROPOSALS) {
                over++;
            } else {
                proposals.add(new Proposal(clean(node.path("topic").asString(""), MAX_TOPIC_CHARS),
                        clean(node.path("summary").asString(""), MAX_TEXT_CHARS), left, right));
            }
        }
        String relation = root.path("topicRelation").asString("");
        Comparison.ComparisonTopicRelation parsed = null;
        for (Comparison.ComparisonTopicRelation r : Comparison.ComparisonTopicRelation.values()) {
            if (r.name().equals(relation)) {
                parsed = r;
            }
        }
        String topic = clean(root.path("topic").asString(""), MAX_TOPIC_CHARS);
        String note = clean(root.path("relationNote").asString(""), MAX_NOTE_CHARS);
        return new Validated(topic.isEmpty() ? null : topic, parsed, note.isEmpty() ? null : note, items,
                List.copyOf(proposals), List.copyOf(dropped), foreign, overLimit, malformed, over);
    }

    /** The author key of an item id ({@code A1.d2} is of {@code A1}). */
    static String ownerOf(String itemId) {
        return itemId.substring(0, itemId.indexOf('.'));
    }

    static String field(ItemCategory category) {
        return switch (category) {
            case DEFINITION -> "definitions";
            case ASSUMPTION -> "assumptions";
            case LIMITATION -> "limitations";
            case POSITION -> "positions";
        };
    }

    static char prefix(ItemCategory category) {
        return switch (category) {
            case DEFINITION -> 'd';
            case ASSUMPTION -> 'a';
            case LIMITATION -> 'l';
            case POSITION -> 'p';
        };
    }

    static ItemCategory categoryOf(String itemId) {
        char c = itemId.charAt(itemId.indexOf('.') + 1);
        for (ItemCategory category : ItemCategory.values()) {
            if (prefix(category) == c) {
                return category;
            }
        }
        throw new IllegalArgumentException("Not an item id: " + itemId);
    }

    /** Labels as {@code P3}: brackets and case of what the model wrote are ignored. */
    static List<String> labelsOf(JsonNode labels) {
        Set<String> found = new LinkedHashSet<>();
        for (JsonNode label : labels) {
            String text = label.asString("").replace("[", "").replace("]", "").strip().toUpperCase(Locale.ROOT);
            if (!text.isEmpty()) {
                found.add(text);
            }
        }
        return List.copyOf(found);
    }

    /**
     * One line of at most {@code max} characters. Markers and tags the model put into the text are removed: the markers of
     * the stored text are exactly those written from the labels of the items, so that marker n is citation n.
     */
    private static String clean(String text, int max) {
        String plain = text.replaceAll("\\[\\s*[Pp]\\d+(?:\\s*[,;]\\s*[Pp]\\d+)*\\s*\\]", "")
                .replaceAll("(?i)" + CitationMarkerParser.TAG_REGEX, "");
        return Texts.cut(plain.replaceAll("\\s+", " ").strip(), max);
    }

    /** What makes two texts of one author and category the same statement: letters and digits, case and accents aside. */
    private static String sameText(String text) {
        return TextFolding.fold(text.replaceAll("[^\\p{L}\\p{N}]+", " ").strip());
    }
}
