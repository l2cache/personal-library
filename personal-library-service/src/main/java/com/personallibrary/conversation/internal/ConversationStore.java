package com.personallibrary.conversation.internal;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.personallibrary.catalog.SqlArrays;
import com.personallibrary.conversation.AnswerReport;
import com.personallibrary.conversation.Citation;
import com.personallibrary.conversation.CitationGap;
import com.personallibrary.conversation.Conversation;
import com.personallibrary.conversation.ConversationSettings;
import com.personallibrary.conversation.Intent;
import com.personallibrary.conversation.Message;
import com.personallibrary.conversation.MessageSnapshot;
import com.personallibrary.conversation.PassageView;
import com.personallibrary.conversation.UnsupportedClaim;
import com.personallibrary.retrieval.FoundPassage;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The tables of the conversation module: conversations, their message tree, the passages and the citations. */
@Repository
public class ConversationStore {

    /** A conversation in the list. */
    public record Summary(UUID id, String title, Instant createdAt, Instant updatedAt, int questions,
            String grounding, String scopeKind) {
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
        jdbc.sql("INSERT INTO conversation (id, title, settings) VALUES (:id, :title, CAST(:settings AS jsonb))")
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

    public List<Summary> list(int limit) {
        return jdbc.sql("""
                SELECT c.id, c.title, c.created_at, c.updated_at,
                       (SELECT count(*) FROM message m WHERE m.conversation_id = c.id AND m.role = 'USER'),
                       c.settings->>'grounding', c.settings->'scope'->>'kind'
                FROM conversation c ORDER BY c.updated_at DESC, c.id DESC LIMIT :limit""")
                .param("limit", limit)
                .query((rs, n) -> new Summary(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getTimestamp(3).toInstant(), rs.getTimestamp(4).toInstant(), rs.getInt(5), rs.getString(6),
                        rs.getString(7)))
                .list();
    }

    public int countConversations() {
        return jdbc.sql("SELECT count(*) FROM conversation").query(Integer.class).single();
    }

    public boolean update(UUID id, String title, ConversationSettings settings) {
        return jdbc.sql("""
                UPDATE conversation SET title = coalesce(:title, title),
                       settings = coalesce(CAST(:settings AS jsonb), settings), updated_at = now()
                WHERE id = :id""").param("id", id).param("title", title)
                .param("settings", settings == null ? null : settings.toJson()).update() > 0;
    }

    /** The conversation's next-question settings after a message was asked with them; names it after its first question. */
    public void asked(UUID id, ConversationSettings settings, String titleIfEmpty) {
        jdbc.sql("""
                UPDATE conversation SET settings = CAST(:settings AS jsonb), updated_at = now(),
                       title = coalesce(title, :title) WHERE id = :id""")
                .param("id", id).param("settings", settings.toJson()).param("title", titleIfEmpty).update();
    }

    public void setActiveLeaf(UUID conversationId, UUID messageId) {
        jdbc.sql("UPDATE conversation SET active_leaf_message_id = :leaf, updated_at = now() WHERE id = :id")
                .param("leaf", messageId).param("id", conversationId).update();
    }

    public boolean deleteConversation(UUID id) {
        return jdbc.sql("DELETE FROM conversation WHERE id = :id").param("id", id).update() > 0;
    }

    // ----- messages

    public void insertMessage(UUID id, UUID conversationId, UUID parentId, Message.Role role, Intent intent,
            String intentSource, String content, Message.Status status, MessageSnapshot snapshot, UUID traceId) {
        jdbc.sql("""
                INSERT INTO message (id, conversation_id, parent_id, role, intent, intent_source, content, status,
                                     settings_snapshot, trace_id, completed_at)
                VALUES (:id, :conversation, :parent, :role, :intent, :source, :content, :status,
                        CAST(:snapshot AS jsonb), :trace, CASE WHEN :status = 'STREAMING' THEN NULL ELSE now() END)""")
                .param("id", id).param("conversation", conversationId).param("parent", parentId)
                .param("role", role.name()).param("intent", intent == null ? null : intent.name())
                .param("source", intentSource).param("content", content).param("status", status.name())
                .param("snapshot", snapshot == null ? null : json.writeValueAsString(snapshot))
                .param("trace", traceId).update();
    }

    /** Ends an assistant message: its text, what it was made with and what was reported, or why it failed. */
    public void finishAnswer(UUID id, Message.Status status, String content, List<UnsupportedClaim> claims,
            MessageSnapshot snapshot, AnswerReport report, String errorCode, String errorMessage) {
        jdbc.sql("""
                UPDATE message SET status = :status, content = :content,
                       unsupported_claims = CAST(:claims AS jsonb), settings_snapshot = CAST(:snapshot AS jsonb),
                       report = CAST(:report AS jsonb), error_code = :code, error_message = :message,
                       completed_at = now()
                WHERE id = :id""").param("id", id).param("status", status.name()).param("content", content)
                .param("claims", json.writeValueAsString(claims))
                .param("snapshot", snapshot == null ? null : json.writeValueAsString(snapshot))
                .param("report", report == null ? null : json.writeValueAsString(report))
                .param("code", errorCode).param("message", errorMessage).update();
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
                   completed_at
            FROM message""";

    private Message message(ResultSet rs, int n) throws SQLException {
        String intent = rs.getString(5);
        String snapshot = rs.getString(9);
        String report = rs.getString(10);
        java.sql.Timestamp completed = rs.getTimestamp(16);
        return new Message(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                Message.Role.valueOf(rs.getString(4)), intent == null ? null : Intent.valueOf(intent), rs.getString(6),
                rs.getString(7), json.readValue(rs.getString(8), new TypeReference<List<UnsupportedClaim>>() { }),
                snapshot == null ? null : json.readValue(snapshot, MessageSnapshot.class),
                report == null ? null : json.readValue(report, AnswerReport.class),
                Message.Status.valueOf(rs.getString(11)), rs.getString(12), rs.getString(13),
                rs.getObject(14, UUID.class), rs.getTimestamp(15).toInstant(),
                completed == null ? null : completed.toInstant());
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
        for (Citation c : citations) {
            jdbc.sql("""
                    INSERT INTO citation (id, message_id, ordinal, label, chunk_id, book_id, section_id, title, authors,
                        edition, chapter_title, section_title, heading_path, printed_page_label, printed_page_end,
                        pdf_page, pdf_page_end, text_generation, char_start, char_end, claim, excerpt, gaps, highlight,
                        created_at)
                    VALUES (:id, :message, :ordinal, :label, :chunk, :book, :section, :title,
                        CAST(:authors AS text[]), :edition, :chapter, :sectionTitle, :path, :printed, :printedEnd,
                        :page, :pageEnd, :generation, :charStart, :charEnd, :claim, :excerpt,
                        CAST(:gaps AS text[]), CAST(:highlight AS jsonb), :createdAt)""")
                    .param("id", c.id()).param("message", c.messageId()).param("ordinal", c.ordinal())
                    .param("label", c.label()).param("chunk", c.chunkId()).param("book", c.bookId())
                    .param("section", c.sectionId()).param("title", c.title())
                    .param("authors", SqlArrays.texts(c.authors())).param("edition", c.edition())
                    .param("chapter", c.chapterTitle()).param("sectionTitle", c.sectionTitle())
                    .param("path", c.headingPath()).param("printed", c.printedPage())
                    .param("printedEnd", c.printedPageEnd()).param("page", c.pdfPage()).param("pageEnd", c.pdfPageEnd())
                    .param("generation", c.textGeneration()).param("charStart", c.charStart())
                    .param("charEnd", c.charEnd()).param("claim", c.claim()).param("excerpt", c.excerpt())
                    .param("gaps", SqlArrays.texts(c.gaps().stream().map(CitationGap::name).toList()))
                    .param("highlight", c.highlight() == null ? null : json.writeValueAsString(c.highlight()))
                    .param("createdAt", java.sql.Timestamp.from(c.createdAt())).update();
        }
    }

    public Optional<Citation> findCitation(UUID id) {
        return jdbc.sql(CITATION_SELECT + " WHERE id = :id").param("id", id).query(this::citation).optional();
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

    private static final String CITATION_SELECT = """
            SELECT id, message_id, ordinal, label, chunk_id, book_id, section_id, title, authors, edition, chapter_title,
                   section_title, heading_path, printed_page_label, printed_page_end, pdf_page, pdf_page_end,
                   text_generation, char_start, char_end, claim, excerpt, gaps, highlight::text, created_at
            FROM citation""";

    private Citation citation(ResultSet rs, int n) throws SQLException {
        Array authors = rs.getArray(9);
        Array gaps = rs.getArray(23);
        String highlight = rs.getString(24);
        JsonNode highlightNode = highlight == null ? null : json.readTree(highlight);
        return new Citation(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getInt(3), rs.getString(4),
                rs.getObject(5, UUID.class), rs.getObject(6, UUID.class), rs.getObject(7, UUID.class), rs.getString(8),
                List.of((String[]) authors.getArray()), rs.getString(10), rs.getString(11), rs.getString(12),
                rs.getString(13), rs.getString(14), rs.getString(15), rs.getInt(16), rs.getInt(17),
                (Long) rs.getObject(18), (Long) rs.getObject(19), (Long) rs.getObject(20), rs.getString(21),
                rs.getString(22), java.util.Arrays.stream((String[]) gaps.getArray()).map(CitationGap::valueOf).toList(),
                highlightNode, rs.getTimestamp(25).toInstant(), null);
    }
}
