package com.personallibrary.model.internal;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.personallibrary.model.ModelException;
import com.personallibrary.model.ModelRole;
import com.personallibrary.model.PromptDocument;
import com.personallibrary.model.PromptRepository;
import com.personallibrary.model.PromptRevision;
import com.personallibrary.model.PromptStatus;
import com.personallibrary.model.PromptValidator;
import com.personallibrary.shared.UuidV7;

import tools.jackson.databind.json.JsonMapper;

@Component
class DefaultPromptRepository implements PromptRepository {

    private static final Logger log = LoggerFactory.getLogger(DefaultPromptRepository.class);

    /** State of one prompt id: the last valid revision and the problem of the current content, if any. */
    private static final class Slot {
        String seenSha;
        PromptDocument active;
        String error;
    }

    private final PromptSources sources;
    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Map<ModelRole, List<PromptValidator>> validators = new java.util.EnumMap<>(ModelRole.class);
    private final Map<String, Slot> slots = new ConcurrentHashMap<>();

    DefaultPromptRepository(@Value("${personal-library.prompts.directory:}") String directory, JdbcClient jdbc,
            JsonMapper json, List<PromptValidator> validatorBeans) {
        this.sources = new PromptSources(directory);
        this.jdbc = jdbc;
        this.json = json;
        for (PromptValidator v : validatorBeans) {
            validators.computeIfAbsent(v.role(), r -> new ArrayList<>()).add(v);
        }
    }

    @Override
    public PromptDocument get(String id) {
        PromptStatus status = status(id);
        if (status.active() == null) {
            throw new ModelException(HttpStatus.INTERNAL_SERVER_ERROR, "PROMPT_INVALID",
                    "Prompt " + id + " is invalid: " + status.error());
        }
        return status.active();
    }

    @Override
    public PromptStatus status(String id) {
        if (!PromptSources.safeId(id)) {
            throw new ModelException(HttpStatus.NOT_FOUND, "PROMPT_NOT_FOUND", "No prompt named " + id);
        }
        Slot slot = slots.computeIfAbsent(id, k -> new Slot());
        synchronized (slot) {
            Optional<PromptSources.Raw> raw = sources.readPrompt(id);
            if (raw.isEmpty()) {
                if (slot.active == null) {
                    slots.remove(id, slot);
                    throw new ModelException(HttpStatus.NOT_FOUND, "PROMPT_NOT_FOUND", "No prompt named " + id);
                }
                slot.error = "The file was removed; the last valid revision stays active";
                return new PromptStatus(id, slot.active, slot.error);
            }
            String sha = sha256(raw.get().bytes());
            if (!sha.equals(slot.seenSha)) {
                load(id, raw.get(), sha, slot);
            }
            return new PromptStatus(id, slot.active, slot.error);
        }
    }

    private void load(String id, PromptSources.Raw raw, String sha, Slot slot) {
        try {
            PromptFileParser.Parsed parsed = PromptFileParser.parse(raw.text());
            List<String> problems = new ArrayList<>();
            PromptDocument doc = validate(id, parsed, sha, raw.origin(), problems);
            if (!problems.isEmpty()) {
                throw new PromptFileParser.FormatException(String.join("; ", problems));
            }
            UUID revisionId = storeRevision(id, doc.version(), sha, parsed);
            slot.active = new PromptDocument(doc.id(), doc.version(), doc.role(), doc.vendor(), doc.model(),
                    doc.variables(), doc.frontmatter(), doc.body(), sha, revisionId, raw.origin());
            slot.error = null;
            slot.seenSha = sha;
        } catch (PromptFileParser.FormatException e) {
            slot.error = e.getMessage();
            slot.seenSha = sha;
            log.warn("Prompt {} is invalid, keeping {}: {}", id,
                    slot.active == null ? "no revision" : "version " + slot.active.version(), e.getMessage());
        }
    }

    private PromptDocument validate(String id, PromptFileParser.Parsed parsed, String sha, String origin,
            List<String> problems) {
        Map<String, Object> fm = parsed.frontmatter();
        if (fm.get("id") != null && !id.equals(String.valueOf(fm.get("id")))) {
            problems.add("id '" + fm.get("id") + "' does not match the file path '" + id + "'");
        }
        int version = 0;
        if (!(fm.get("version") instanceof Integer v) || v < 1) {
            problems.add("version must be a positive integer");
        } else {
            version = v;
        }
        ModelRole role = null;
        try {
            role = ModelRole.fromKey(String.valueOf(fm.get("role")));
        } catch (IllegalArgumentException e) {
            problems.add("role must be one of generation, classification, embeddings");
        }
        String vendor = text(fm, "vendor", problems);
        String model = text(fm, "model", problems);
        List<String> variables = new ArrayList<>();
        Object declared = fm.get("variables");
        if (declared instanceof List<?> list) {
            list.forEach(o -> variables.add(String.valueOf(o)));
        } else if (declared != null) {
            problems.add("variables must be a list of names");
        }
        if (role != null && problems.isEmpty()) {
            PromptValidator.Draft draft = new PromptValidator.Draft(id, fm, parsed.body(), variables, this::resource);
            for (PromptValidator validator : validators.getOrDefault(role, List.of())) {
                problems.addAll(validator.problems(draft));
            }
        }
        return new PromptDocument(id, version, role, vendor, model, List.copyOf(variables), java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(fm)),
                parsed.body(), sha, null, origin);
    }

    private static String text(Map<String, Object> fm, String key, List<String> problems) {
        Object value = fm.get(key);
        if (!(value instanceof String s) || s.isBlank()) {
            problems.add(key + " is required");
            return null;
        }
        return s.trim();
    }

    private UUID storeRevision(String id, int version, String sha, PromptFileParser.Parsed parsed) {
        String frontmatterJson = json.writeValueAsString(parsed.frontmatter());
        return jdbc.sql("""
                INSERT INTO prompt_revision (id, prompt_id, version, sha256, frontmatter, body)
                VALUES (:id, :promptId, :version, :sha, CAST(:fm AS jsonb), :body)
                ON CONFLICT (prompt_id, sha256) DO UPDATE SET prompt_id = EXCLUDED.prompt_id
                RETURNING id
                """)
                .param("id", UuidV7.generate()).param("promptId", id).param("version", version)
                .param("sha", sha).param("fm", frontmatterJson).param("body", parsed.body())
                .query(UUID.class).single();
    }

    @Override
    public List<PromptStatus> list() {
        List<PromptStatus> result = new ArrayList<>();
        for (String id : sources.listIds()) {
            try {
                result.add(status(id));
            } catch (ModelException e) {
                // removed between listing and reading
            }
        }
        return result;
    }

    @Override
    public Optional<String> resource(String relativePath) {
        return sources.read(relativePath).map(PromptSources.Raw::text);
    }

    @Override
    public List<PromptRevision> revisions(String promptId) {
        return jdbc.sql("SELECT * FROM prompt_revision WHERE prompt_id = :id ORDER BY first_seen_at DESC, id DESC")
                .param("id", promptId).query(this::mapRevision).list();
    }

    @Override
    public Optional<PromptRevision> revision(UUID id) {
        return jdbc.sql("SELECT * FROM prompt_revision WHERE id = :id").param("id", id).query(this::mapRevision)
                .optional();
    }

    @SuppressWarnings("unchecked")
    private PromptRevision mapRevision(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        Map<String, Object> frontmatter = json.readValue(rs.getString("frontmatter"), Map.class);
        return new PromptRevision(rs.getObject("id", UUID.class), rs.getString("prompt_id"), rs.getInt("version"),
                rs.getString("sha256"), frontmatter, rs.getString("body"),
                rs.getObject("first_seen_at", java.time.OffsetDateTime.class).toInstant());
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String sha256(String text) {
        return sha256(text.getBytes(StandardCharsets.UTF_8));
    }
}
