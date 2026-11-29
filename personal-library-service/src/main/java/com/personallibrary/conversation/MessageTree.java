package com.personallibrary.conversation;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The messages of one conversation as the tree they form: a message names its parent, a question follows an answer (or
 * nothing, at the root), an answer follows its question.
 *
 * <p>The tree has two kinds of fork, and both are "siblings": several questions after one answer (the owner went another
 * way from there: a branch) and several answers to one question (the answer was made again with other settings: a
 * regeneration). {@link #siblings} lists either kind, oldest first (ids are time-ordered).
 *
 * <p>The conversation shows one path from the root to a leaf. {@link #path} reads it, {@link #leafUnder} says which leaf
 * the path ends in when the owner picks a message in the middle of it: below the picked message the newest child is
 * followed at every fork, so choosing a branch brings back where that branch last ended.
 */
public final class MessageTree {

    private final Map<UUID, Message> byId = new LinkedHashMap<>();
    private final Map<UUID, List<Message>> children = new LinkedHashMap<>();
    private final List<Message> roots = new ArrayList<>();

    public MessageTree(Collection<Message> messages) {
        List<Message> ordered = new ArrayList<>(messages);
        ordered.sort(Comparator.comparing(m -> m.id().toString()));
        for (Message m : ordered) {
            byId.put(m.id(), m);
        }
        for (Message m : ordered) {
            if (m.parentId() == null || !byId.containsKey(m.parentId())) {
                roots.add(m);
            } else {
                children.computeIfAbsent(m.parentId(), k -> new ArrayList<>()).add(m);
            }
        }
    }

    public Optional<Message> find(UUID id) {
        return Optional.ofNullable(id == null ? null : byId.get(id));
    }

    /** The messages that follow {@code id} (answers of a question, questions after an answer), oldest first. */
    public List<Message> children(UUID id) {
        return children.getOrDefault(id, List.of());
    }

    /** The messages without a parent: the first questions of the conversation, oldest first. */
    public List<Message> roots() {
        return List.copyOf(roots);
    }

    /**
     * The messages that share the parent of {@code id}, itself included, oldest first. Empty when there is no such
     * message.
     */
    public List<Message> siblings(UUID id) {
        Message m = id == null ? null : byId.get(id);
        if (m == null) {
            return List.of();
        }
        return m.parentId() == null || !byId.containsKey(m.parentId()) ? roots() : children(m.parentId());
    }

    /** The path from the root to {@code leafId}, in reading order; empty for an unknown message. */
    public List<Message> path(UUID leafId) {
        List<Message> path = new ArrayList<>();
        for (Message m = leafId == null ? null : byId.get(leafId); m != null;
                m = m.parentId() == null ? null : byId.get(m.parentId())) {
            path.add(0, m);
        }
        return path;
    }

    /**
     * The leaf the path through {@code id} ends in: {@code id} itself when nothing follows it, else the newest child,
     * and below it the newest child again.
     */
    public UUID leafUnder(UUID id) {
        UUID at = id;
        while (!children(at).isEmpty()) {
            List<Message> next = children(at);
            at = next.get(next.size() - 1).id();
        }
        return at;
    }

    /**
     * The settings the questions that follow {@code leafId} are asked with when the path to it holds an answer that was made
     * again with settings of its own (a regeneration): those of the nearest such answer. A branch keeps how it was asked; a
     * path without one is asked with the conversation's own settings, which are the defaults of every new root, so this is
     * empty for it. Answers from before the settings were stored have none and do not count.
     */
    public Optional<ConversationSettings> branchSettings(UUID leafId) {
        List<Message> path = path(leafId);
        for (int i = path.size() - 1; i >= 0; i--) {
            Message m = path.get(i);
            if (m.role() == Message.Role.ASSISTANT && m.snapshot() != null && m.snapshot().regeneratedFrom() != null
                    && m.snapshot().settings() != null) {
                return Optional.of(m.snapshot().settings());
            }
        }
        return Optional.empty();
    }

    /** The newest message with no child, or null for an empty tree. */
    public UUID newestLeaf() {
        UUID best = null;
        for (Message m : byId.values()) {
            if (children(m.id()).isEmpty() && (best == null || m.id().toString().compareTo(best.toString()) > 0)) {
                best = m.id();
            }
        }
        return best;
    }

    public int size() {
        return byId.size();
    }
}
