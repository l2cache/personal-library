package com.personallibrary.conversation.internal;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.personallibrary.catalog.SqlArrays;
import com.personallibrary.conversation.AnswerReport;
import com.personallibrary.conversation.Citation;
import com.personallibrary.conversation.CitationAnchor;
import com.personallibrary.conversation.CitationGap;
import com.personallibrary.conversation.CitationHighlight;
import com.personallibrary.conversation.Comparison;
import com.personallibrary.conversation.Conversation;
import com.personallibrary.conversation.ConversationSettings;
import com.personallibrary.conversation.Intent;
import com.personallibrary.conversation.IntentInputs;
import com.personallibrary.conversation.Message;
import com.personallibrary.conversation.MessageSnapshot;
import com.personallibrary.conversation.PassageView;
import com.personallibrary.conversation.UnsupportedClaim;
import com.personallibrary.retrieval.FoundPassage;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** The tables of the conversation module: conversations, their message tree, the passages and the citations. */
@Repository
public class ConversationStore {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ConversationStore.class);
    private final Set<UUID> damagedLogged = ConcurrentHashMap.newKeySet();

    /**
     * A conversation in the list.
     *
     * @param lastQuestion the newest question of any branch, cut for display; null when nothing was asked
     * @param snippet      a search: the first question or answer that holds the searched text, null when only the title
     *                     matched or no search was made
     */
    public record Summary(UUID id, String title, Instant createdAt, Instant updatedAt, int questions,
            String grounding, String scopeKind, String lastQuestion, String snippet) {
    }

    /** The order of the conversation list. */
    public enum Order {
        /** Last used first. */
        RECENT("c.updated_at DESC, c.id DESC"),
        /** Newest conversation first. */
        CREATED("c.created_at DESC, c.id DESC"),
        /** By title, a conversation without one last. */
        TITLE("lower(c.title) ASC NULLS LAST, c.id DESC");

        private final String sql;

        Order(String sql) {
            this.sql = sql;
        }
    }

    /** A passage with the label the answer cites it by. */
    public record LabelledPassage(String label, FoundPassage passage) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;

    ConversationStore(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    // ----- conversations

    public void insertConversation(UUID id, String title, ConversationSettings settings) {
        // a title given at creation is the owner's: only a title cut from the first question may be replaced by a generated one
        jdbc.sql("""
                INSERT INTO conversation (id, title, title_source, settings)
                VALUES (:id, :title, CASE WHEN CAST(:title AS text) IS NULL THEN 'QUESTION' ELSE 'OWNER' END,
                        CAST(:settings AS jsonb))""")
                .param("id", id).param("title", title).param("settings", settings.toJson()).update();
    }

    public Optional<Conversation> findConversation(UUID id) {
        return jdbc.sql("""
                SELECT id, title, settings::text, active_leaf_message_id, created_at, updated_at
                FROM conversation WHERE id = :id""").param("id", id).query(this::conversation).optional();
    }

    private Conversation conversation(ResultSet rs, int n) throws SQLException {
        return new Conversation(rs.getObject(1, UUID.class), rs.getString(2), ConversationSettings.fromJson(rs.getString(3)),
                rs.getObject(4, UUID.class), rs.getTimestamp(5).toInstant(), rs.getTimestamp(6).toInstant());
    }

    /** Characters of the question and of the snippet that the list shows. */
    static final int LIST_TEXT_CHARS = 200;
    private static final int SNIPPET_BEFORE = 60;
    /**
     * The citation markers ({@code [P1]}, {@code [P1, P3]}) and the tags of an answer ({@link CitationMarkerParser#TAG_NAMES}):
     * not words of it. Case-insensitive ({@code regexp_replace} flag {@code i}).
     */
    private static final String MARKUP = "'[\\[]\\s*[Pp][0-9]+(\\s*[,;]\\s*[Pp][0-9]+)*\\s*[\\]]|"
            + CitationMarkerParser.TAG_REGEX + "'";

    /**
     * The conversations in the given order. A search keeps those whose title, or any question or answer of any branch,
     * contains the text (case as typed; {@code %} and {@code _} are ordinary characters). Answers are searched without
     * their citation markers and tags, so a search for {@code P1} does not find every answer that cites a passage, and
     * the snippet (cut here, around the text, at {@value #LIST_TEXT_CHARS} characters) never shows them.
     */
    public List<Summary> list(int limit, String search, Order order) {
        String text = search == null || search.isBlank() ? null : search.strip();
        String pattern = text == null ? null : "%" + escapeLike(text) + "%";
        return jdbc.sql("""
                SELECT c.id, c.title, c.created_at, c.updated_at,
                       (SELECT count(*) FROM message m WHERE m.conversation_id = c.id AND m.role = 'USER'),
                       c.settings->>'grounding', c.settings->'scope'->>'kind',
                       (SELECT CASE WHEN length(m.content) > %1$d THEN left(m.content, %1$d - 1) || '…' ELSE m.content END
                        FROM message m WHERE m.conversation_id = c.id AND m.role = 'USER' ORDER BY m.id DESC LIMIT 1),
                       CASE WHEN hit.flat IS NULL THEN NULL ELSE
                           (CASE WHEN strpos(lower(hit.flat), lower(CAST(:text AS text))) > %2$d + 1 THEN '…' ELSE '' END)
                           || substr(hit.flat, greatest(1, strpos(lower(hit.flat), lower(CAST(:text AS text))) - %2$d), %1$d)
                           || (CASE WHEN greatest(1, strpos(lower(hit.flat), lower(CAST(:text AS text))) - %2$d) + %1$d
                                         <= length(hit.flat) THEN '…' ELSE '' END) END
                FROM conversation c
                LEFT JOIN LATERAL (
                    SELECT f.flat FROM (
                        SELECT m.id, regexp_replace(regexp_replace(m.content, %3$s, '', 'gi'), '\\s+', ' ', 'g') AS flat
                        FROM message m WHERE m.conversation_id = c.id AND m.content ILIKE CAST(:pattern AS text)) f
                    WHERE f.flat ILIKE CAST(:pattern AS text) ORDER BY f.id LIMIT 1) hit
                    ON CAST(:pattern AS text) IS NOT NULL
                WHERE CAST(:pattern AS text) IS NULL OR c.title ILIKE CAST(:pattern AS text) OR hit.flat IS NOT NULL
                ORDER BY %4$s LIMIT :limit""".formatted(LIST_TEXT_CHARS, SNIPPET_BEFORE, MARKUP, order.sql))
                .param("pattern", pattern).param("text", text).param("limit", limit)
                .query((rs, n) -> new Summary(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getTimestamp(3).toInstant(), rs.getTimestamp(4).toInstant(), rs.getInt(5), rs.getString(6),
                        rs.getString(7), rs.getString(8), rs.getString(9)))
                .list();
    }

    private static String escapeLike(String text) {
        return text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    public int countConversations() {
        return jdbc.sql("SELECT count(*) FROM conversation").query(Integer.class).single();
    }

    /** Renames (a title given is the owner's) and/or replaces the settings; a null leaves that part as it is. */
    public boolean update(UUID id, String title, ConversationSettings settings) {
        return jdbc.sql("""
                UPDATE conversation SET title = coalesce(:title, title),
                       title_source = CASE WHEN CAST(:title AS text) IS NULL THEN title_source ELSE 'OWNER' END,
                       settings = coalesce(CAST(:settings AS jsonb), settings), updated_at = now()
                WHERE id = :id""").param("id", id).param("title", title)
                .param("settings", settings == null ? null : settings.toJson()).update() > 0;
    }

    /** A question was asked: the conversation is used now and, when it has no title, is named after the question. */
    public void asked(UUID id, String titleIfEmpty) {
        jdbc.sql("UPDATE conversation SET updated_at = now(), title = coalesce(title, :title) WHERE id = :id")
                .param("id", id).param("title", titleIfEmpty).update();
    }

    /** The title a model gave, kept only while the title is still the one cut from the first question. */
    public boolean setGeneratedTitle(UUID id, String title) {
        return jdbc.sql("""
                UPDATE conversation SET title = :title, title_source = 'GENERATED'
                WHERE id = :id AND title_source = 'QUESTION'""").param("id", id).param("title", title).update() > 0;
    }

    /** Whether the title of the conversation is still the one cut from its first question (so a generated one may replace it). */
    public boolean titleIsFromQuestion(UUID id) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM conversation WHERE id = :id AND title_source = 'QUESTION')")
                .param("id", id).query(Boolean.class).single();
    }

    /** The conversation was used (an answer was made again): it moves to the top of the recent list. */
    public void touch(UUID id) {
        jdbc.sql("UPDATE conversation SET updated_at = now() WHERE id = :id").param("id", id).update();
    }

    /**
     * Locks the conversation row for the rest of the transaction, so that the questions of one conversation are taken one
     * at a time. False when there is no such conversation.
     */
    public boolean lock(UUID id) {
        return jdbc.sql("SELECT id FROM conversation WHERE id = :id FOR UPDATE").param("id", id).query(UUID.class)
                .optional().isPresent();
    }

    public boolean hasStreamingAnswer(UUID conversationId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM message WHERE conversation_id = :id AND status = 'STREAMING')")
                .param("id", conversationId).query(Boolean.class).single();
    }

    public void setActiveLeaf(UUID conversationId, UUID messageId) {
        jdbc.sql("UPDATE conversation SET active_leaf_message_id = :leaf, updated_at = now() WHERE id = :id")
                .param("leaf", messageId).param("id", conversationId).update();
    }

    /** Moves the active leaf without counting it as use of the conversation (looking at another branch is not asking). */
    public void setActiveLeafQuietly(UUID conversationId, UUID messageId) {
        jdbc.sql("UPDATE conversation SET active_leaf_message_id = :leaf WHERE id = :id")
                .param("leaf", messageId).param("id", conversationId).update();
    }

    public boolean deleteConversation(UUID id) {
        return jdbc.sql("DELETE FROM conversation WHERE id = :id").param("id", id).update() > 0;
    }

    // ----- messages

    public void insertMessage(UUID id, UUID conversationId, UUID parentId, Message.Role role, Intent intent,
            String intentSource, IntentInputs inputs, String content, Message.Status status, MessageSnapshot snapshot,
            UUID traceId) {
        jdbc.sql("""
                INSERT INTO message (id, conversation_id, parent_id, role, intent, intent_source, intent_inputs, content,
                                     status, settings_snapshot, trace_id, completed_at)
                VALUES (:id, :conversation, :parent, :role, :intent, :source, CAST(:inputs AS jsonb), :content, :status,
                        CAST(:snapshot AS jsonb), :trace, CASE WHEN :status = 'STREAMING' THEN NULL ELSE now() END)""")
                .param("inputs", inputs == null ? null : json.writeValueAsString(inputs))
                .param("id", id).param("conversation", conversationId).param("parent", parentId)
                .param("role", role.name()).param("intent", intent == null ? null : intent.name())
                .param("source", intentSource).param("content", content).param("status", status.name())
                .param("snapshot", snapshot == null ? null : json.writeValueAsString(snapshot))
                .param("trace", traceId).update();
    }

    /** Records the intent a question or an answer was made with once it is known (a question asked in Auto is routed after it was stored). */
    public void setIntent(UUID id, Intent intent, String intentSource, IntentInputs inputs) {
        jdbc.sql("""
                UPDATE message SET intent = :intent, intent_source = :source, intent_inputs = CAST(:inputs AS jsonb)
                WHERE id = :id""").param("id", id).param("intent", intent == null ? null : intent.name())
                .param("source", intentSource)
                .param("inputs", inputs == null ? null : json.writeValueAsString(inputs)).update();
    }

    /** The snapshot of an answer that is still being written (its intent became known, its search was made). */
    public boolean updateSnapshot(UUID id, MessageSnapshot snapshot) {
        return jdbc.sql("UPDATE message SET settings_snapshot = CAST(:snapshot AS jsonb) WHERE id = :id AND status = 'STREAMING'")
                .param("id", id).param("snapshot", json.writeValueAsString(snapshot)).update() > 0;
    }

    /**
     * Ends an assistant message that is still being written: its text, what it was made with and what was reported, or why
     * it failed. A message that has ended stays as it is; the result says whether this call ended it.
     */
    public boolean finishAnswer(UUID id, Message.Status status, String content, List<UnsupportedClaim> claims,
            MessageSnapshot snapshot, AnswerReport report, String errorCode, String errorMessage) {
        return finishAnswer(id, status, content, claims, snapshot, report, errorCode, errorMessage, null);
    }

    /** As above, with the structured result of the answer (a comparison) stored in the same statement. */
    public boolean finishAnswer(UUID id, Message.Status status, String content, List<UnsupportedClaim> claims,
            MessageSnapshot snapshot, AnswerReport report, String errorCode, String errorMessage, Comparison comparison) {
        return jdbc.sql("""
                UPDATE message SET status = :status, content = :content, structured = CAST(:structured AS jsonb),
                       unsupported_claims = CAST(:claims AS jsonb), settings_snapshot = CAST(:snapshot AS jsonb),
                       report = CAST(:report AS jsonb), error_code = :code, error_message = :message,
                       completed_at = now()
                WHERE id = :id AND status = 'STREAMING'""").param("id", id).param("status", status.name()).param("content", content)
                .param("claims", json.writeValueAsString(claims))
                .param("snapshot", snapshot == null ? null : json.writeValueAsString(snapshot))
                .param("report", report == null ? null : json.writeValueAsString(report))
                .param("structured", comparison == null ? null : json.writeValueAsString(comparison))
                .param("code", errorCode).param("message", errorMessage).update() > 0;
    }

    public Optional<Message> findMessage(UUID id) {
        return jdbc.sql(MESSAGE_SELECT + " WHERE id = :id").param("id", id).query(this::message).optional();
    }

    /** Every message of the conversation, oldest first (ids are time-ordered). */
    public List<Message> messages(UUID conversationId) {
        return jdbc.sql(MESSAGE_SELECT + " WHERE conversation_id = :id ORDER BY id").param("id", conversationId)
                .query(this::message).list();
    }

    private static final String MESSAGE_SELECT = """
            SELECT id, conversation_id, parent_id, role, intent, intent_source, content, unsupported_claims::text,
                   settings_snapshot::text, report::text, status, error_code, error_message, trace_id, created_at,
                   completed_at, intent_inputs::text, structured::text
            FROM message""";

    private Message message(ResultSet rs, int n) throws SQLException {
        String intent = rs.getString(5);
        String snapshot = rs.getString(9);
        String report = rs.getString(10);
        Timestamp completed = rs.getTimestamp(16);
        String structured = rs.getString(18);
        Comparison comparison = comparison(rs.getObject(1, UUID.class), structured);
        return new Message(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                Message.Role.valueOf(rs.getString(4)), intent == null ? null : Intent.valueOf(intent), rs.getString(6),
                rs.getString(7), json.readValue(rs.getString(8), new TypeReference<List<UnsupportedClaim>>() { }),
                snapshot == null ? null : json.readValue(snapshot, MessageSnapshot.class),
                report == null ? null : json.readValue(report, AnswerReport.class),
                Message.Status.valueOf(rs.getString(11)), rs.getString(12), rs.getString(13),
                rs.getObject(14, UUID.class), rs.getTimestamp(15).toInstant(),
                completed == null ? null : completed.toInstant(),
                inputs(rs.getObject(1, UUID.class), rs.getString(17)),
                comparison, structured != null && comparison == null ? Message.COMPARISON_UNREADABLE : null);
    }

    /**
     * The comparison of an answer as stored; unreadable JSON reads as none, so one damaged row never breaks a
     * conversation (the text of the answer, which is stored apart, is still shown).
     */
    private Comparison comparison(UUID messageId, String stored) {
        if (stored == null) {
            return null;
        }
        try {
            return json.readValue(stored, Comparison.class);
        } catch (RuntimeException e) {
            if (damagedLogged.size() < 1000 && damagedLogged.add(messageId)) {
                log.warn("The comparison of message {} cannot be read ({}); the message is shown without it", messageId,
                        e.getClass().getSimpleName());
            }
            return null;
        }
    }

    /** The inputs of an intent as stored; unreadable JSON reads as none, so one damaged row never breaks a conversation. */
    private IntentInputs inputs(UUID messageId, String stored) {
        if (stored == null) {
            return null;
        }
        try {
            return json.readValue(stored, IntentInputs.class);
        } catch (RuntimeException e) {
            if (damagedLogged.size() < 1000 && damagedLogged.add(messageId)) { // once per message, bounded
                log.warn("The intent inputs of message {} cannot be read ({}); the message is shown without them",
                        messageId, e.getClass().getSimpleName());
            }
            return null;
        }
    }

    /** An answer that was being written when the application stopped never finishes: it is failed. */
    public int failInterrupted() {
        return jdbc.sql("""
                UPDATE message SET status = 'FAILED', error_code = 'INTERRUPTED',
                       error_message = 'The application stopped before the answer was complete', completed_at = now()
                WHERE status = 'STREAMING'""").update();
    }

    // ----- passages

    public void insertPassages(UUID messageId, List<LabelledPassage> passages) {
        for (LabelledPassage labelled : passages) {
            FoundPassage p = labelled.passage();
            jdbc.sql("""
                    INSERT INTO message_passage (message_id, label, rank, chunk_id, book_id, score, passage)
                    VALUES (:message, :label, :rank, :chunk, :book, :score, CAST(:passage AS jsonb))""")
                    .param("message", messageId).param("label", labelled.label()).param("rank", p.rank())
                    .param("chunk", p.chunkId()).param("book", p.book().id()).param("score", p.score())
                    .param("passage", json.writeValueAsString(p)).update();
        }
    }

    /** The passages of messages as views (no text), by message, in label order. */
    public Map<UUID, List<PassageView>> passageViews(Collection<UUID> messageIds) {
        Map<UUID, List<PassageView>> views = new HashMap<>();
        if (messageIds.isEmpty()) {
            return views;
        }
        jdbc.sql("""
                SELECT message_id, label, (passage - 'text')::text FROM message_passage
                WHERE message_id = ANY (CAST(:ids AS uuid[])) ORDER BY message_id, rank""")
                .param("ids", SqlArrays.uuids(messageIds))
                .query((rs, n) -> {
                    FoundPassage passage = json.readValue(rs.getString(3), FoundPassage.class);
                    views.computeIfAbsent(rs.getObject(1, UUID.class), k -> new ArrayList<>())
                            .add(PassageView.of(rs.getString(2), passage));
                    return 0;
                }).list();
        return views;
    }

    // ----- citations

    public void insertCitations(List<Citation> citations) {
        insertCitations(null, citations);
    }

    /** Stores citations that belong to a discovery run ({@code discoveryRunId}) or, when it is null, to their message. */
    public void insertCitations(UUID discoveryRunId, List<Citation> citations) {
        for (Citation c : citations) {
            jdbc.sql("""
                    INSERT INTO citation (id, message_id, discovery_run_id, ordinal, label, marker_start, chunk_id, book_id, section_id, title, authors,
                        edition, chapter_title, section_title, heading_path, printed_page_label, printed_page_end,
                        pdf_page, pdf_page_end, text_generation, char_start, char_end, claim, excerpt, gaps, highlight,
                        anchor, created_at)
                    VALUES (:id, :message, :run, :ordinal, :label, :markerStart, (SELECT id FROM chunk WHERE id = :chunk), :book, :section, :title,
                        CAST(:authors AS text[]), :edition, :chapter, :sectionTitle, :path, :printed, :printedEnd,
                        :page, :pageEnd, :generation, :charStart, :charEnd, :claim, :excerpt,
                        CAST(:gaps AS text[]), CAST(:highlight AS jsonb), CAST(:anchor AS jsonb), :createdAt)""")
                    .param("id", c.id()).param("message", c.messageId()).param("run", discoveryRunId).param("ordinal", c.ordinal())
                    .param("label", c.label()).param("markerStart", c.markerStart()).param("chunk", c.chunkId()).param("book", c.bookId())
                    .param("section", c.sectionId()).param("title", c.title())
                    .param("authors", SqlArrays.texts(c.authors())).param("edition", c.edition())
                    .param("chapter", c.chapterTitle()).param("sectionTitle", c.sectionTitle())
                    .param("path", c.headingPath()).param("printed", c.printedPage())
                    .param("printedEnd", c.printedPageEnd()).param("page", c.pdfPage()).param("pageEnd", c.pdfPageEnd())
                    .param("generation", c.textGeneration()).param("charStart", c.charStart())
                    .param("charEnd", c.charEnd()).param("claim", c.claim()).param("excerpt", c.excerpt())
                    .param("gaps", SqlArrays.texts(c.gaps().stream().map(CitationGap::name).toList()))
                    .param("highlight", c.highlight() == null ? null : json.writeValueAsString(c.highlight()))
                    .param("anchor", c.anchor() == null ? null : json.writeValueAsString(c.anchor()))
                    .param("createdAt", Timestamp.from(c.createdAt())).update();
        }
    }

    public Optional<Citation> findCitation(UUID id) {
        return jdbc.sql(CITATION_SELECT + " WHERE id = :id").param("id", id).query(this::citation).optional();
    }

    /**
     * Stores the rectangles of a citation, and the corrected span when there is one. A result that is older than the one
     * stored is not written (two readers computed at once; the later one wins). False when nothing was written.
     */
    public boolean updateHighlight(UUID citationId, CitationHighlight highlight, CitationHighlighter.SpanFix fix) {
        var statement = jdbc.sql("""
                UPDATE citation SET highlight = CAST(:highlight AS jsonb),
                    char_start = coalesce(:charStart, char_start), char_end = coalesce(:charEnd, char_end),
                    pdf_page = coalesce(:pdfPage, pdf_page), pdf_page_end = coalesce(:pdfPageEnd, pdf_page_end),
                    printed_page_label = CASE WHEN :fixed THEN :printed ELSE printed_page_label END,
                    printed_page_end = CASE WHEN :fixed THEN :printedEnd ELSE printed_page_end END
                WHERE id = :id AND (highlight IS NULL OR highlight->>'computedAt' IS NULL
                    OR (highlight->>'computedAt')::timestamptz <= CAST(:at AS timestamptz))""")
                .param("highlight", json.writeValueAsString(highlight)).param("id", citationId)
                .param("at", Timestamp.from(highlight.computedAt()))
                .param("fixed", fix != null)
                .param("charStart", fix == null ? null : fix.charStart()).param("charEnd", fix == null ? null : fix.charEnd())
                .param("pdfPage", fix == null ? null : fix.pdfPage()).param("pdfPageEnd", fix == null ? null : fix.pdfPageEnd())
                .param("printed", fix == null ? null : fix.printedPage())
                .param("printedEnd", fix == null ? null : fix.printedPageEnd());
        return statement.update() > 0;
    }

    /** What is kept to find a citation's span again; empty for a citation made without one. */
    public Optional<CitationAnchor> anchor(UUID citationId) {
        return jdbc.sql("SELECT anchor::text FROM citation WHERE id = :id AND anchor IS NOT NULL")
                .param("id", citationId).query((rs, n) -> json.readValue(rs.getString(1), CitationAnchor.class))
                .optional();
    }

    /** The citations of messages by message, in marker order. */
    public Map<UUID, List<Citation>> citations(Collection<UUID> messageIds) {
        Map<UUID, List<Citation>> found = new LinkedHashMap<>();
        if (messageIds.isEmpty()) {
            return found;
        }
        jdbc.sql(CITATION_SELECT + " WHERE message_id = ANY (CAST(:ids AS uuid[])) ORDER BY message_id, ordinal")
                .param("ids", SqlArrays.uuids(messageIds)).query(this::citation).list()
                .forEach(c -> found.computeIfAbsent(c.messageId(), k -> new ArrayList<>()).add(c));
        return found;
    }

    /** The citations of a discovery run in ordinal order. */
    public List<Citation> runCitations(UUID discoveryRunId) {
        return jdbc.sql(CITATION_SELECT + " WHERE discovery_run_id = :run ORDER BY ordinal").param("run", discoveryRunId)
                .query(this::citation).list();
    }

    private static final String CITATION_SELECT = """
            SELECT id, message_id, ordinal, label, marker_start, chunk_id, book_id, section_id, title, authors, edition, chapter_title,
                   section_title, heading_path, printed_page_label, printed_page_end, pdf_page, pdf_page_end,
                   text_generation, char_start, char_end, claim, excerpt, gaps, highlight::text AS highlight,
                   created_at
            FROM citation""";

    private Citation citation(ResultSet rs, int n) throws SQLException {
        Array authors = rs.getArray("authors");
        Array gaps = rs.getArray("gaps");
        String highlight = rs.getString("highlight");
        return new Citation(rs.getObject("id", UUID.class), rs.getObject("message_id", UUID.class), rs.getInt("ordinal"),
                rs.getString("label"), rs.getInt("marker_start"), rs.getObject("chunk_id", UUID.class),
                rs.getObject("book_id", UUID.class), rs.getObject("section_id", UUID.class), rs.getString("title"),
                List.of((String[]) authors.getArray()), rs.getString("edition"), rs.getString("chapter_title"),
                rs.getString("section_title"), rs.getString("heading_path"), rs.getString("printed_page_label"),
                rs.getString("printed_page_end"), rs.getInt("pdf_page"), rs.getInt("pdf_page_end"),
                (Long) rs.getObject("text_generation"), (Long) rs.getObject("char_start"),
                (Long) rs.getObject("char_end"), rs.getString("claim"), rs.getString("excerpt"),
                Arrays.stream((String[]) gaps.getArray()).map(CitationGap::valueOf).toList(),
                highlight == null ? null : json.readValue(highlight, CitationHighlight.class), null, rs.getTimestamp("created_at").toInstant(),
                null);
    }
}
