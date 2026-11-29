package com.personallibrary.catalog;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.BookId;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** The {@link ExcerptPolicy} of books: read for many books at once (a citation per book), set one book at a time. */
@Service
public class ExcerptPolicies {

    private final JdbcClient jdbc;

    ExcerptPolicies(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The policy of each of the books; a book that does not exist is absent from the result. */
    public Map<UUID, ExcerptPolicy> of(Collection<UUID> bookIds) {
        Map<UUID, ExcerptPolicy> found = new HashMap<>();
        if (bookIds.isEmpty()) {
            return found;
        }
        jdbc.sql("SELECT id, excerpt_policy FROM book WHERE id = ANY (:ids)")
                .param("ids", bookIds.toArray(UUID[]::new))
                .query((rs, n) -> {
                    found.put(rs.getObject(1, UUID.class), ExcerptPolicy.valueOf(rs.getString(2)));
                    return null;
                }).list();
        return found;
    }

    /** @throws ApiException {@code BOOK_NOT_FOUND} (404) */
    public ExcerptPolicy of(BookId id) {
        ExcerptPolicy policy = of(List.of(id.value())).get(id.value());
        if (policy == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "BOOK_NOT_FOUND", "No such book");
        }
        return policy;
    }

    /** @throws ApiException {@code BOOK_NOT_FOUND} (404) */
    public ExcerptPolicy set(BookId id, ExcerptPolicy policy) {
        int updated = jdbc.sql("UPDATE book SET excerpt_policy = :policy WHERE id = :id")
                .param("policy", policy.name()).param("id", id.value()).update();
        if (updated == 0) {
            throw new ApiException(HttpStatus.NOT_FOUND, "BOOK_NOT_FOUND", "No such book");
        }
        return policy;
    }
}
