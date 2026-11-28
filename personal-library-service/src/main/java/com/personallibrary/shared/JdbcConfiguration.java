package com.personallibrary.shared;

import java.util.List;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jdbc.repository.config.AbstractJdbcConfiguration;
import org.springframework.data.jdbc.repository.config.EnableJdbcAuditing;

/**
 * The one Spring Data JDBC configuration of the application: the conventions for every aggregate root and the
 * registry of converters that modules contribute ({@link JdbcConverters}). Conventions:
 * <ul>
 *   <li>the id is an application-assigned UUIDv7 ({@link UuidV7#generate()}) in a {@code UUID id} component;</li>
 *   <li>a {@code Long version} component annotated {@code @Version} (column {@code version bigint NOT NULL DEFAULT 0})
 *       is {@code null} for a new aggregate, which makes Spring Data insert instead of update;</li>
 *   <li>{@code @CreatedDate Instant createdAt} and {@code @LastModifiedDate Instant updatedAt} are filled by the
 *       auditing enabled here.</li>
 * </ul>
 * There MUST be no other subclass of {@code AbstractJdbcConfiguration} in the application: it would replace this one.
 */
@Configuration
@EnableJdbcAuditing
class JdbcConfiguration extends AbstractJdbcConfiguration {

    private final List<JdbcConverters> contributors;

    JdbcConfiguration(ObjectProvider<JdbcConverters> contributors) {
        this.contributors = contributors.orderedStream().toList();
    }

    @Override
    protected List<?> userConverters() {
        return contributors.stream().flatMap(c -> c.converters().stream()).toList();
    }
}
