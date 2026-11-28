package com.personallibrary.shared;

import org.springframework.context.annotation.Configuration;
import org.springframework.data.jdbc.repository.config.EnableJdbcAuditing;

/**
 * Conventions for every Spring Data JDBC aggregate root:
 * <ul>
 *   <li>the id is an application-assigned UUIDv7 ({@link UuidV7#generate()}) in a {@code UUID id} component;</li>
 *   <li>a {@code Long version} component annotated {@code @Version} (column {@code version bigint NOT NULL DEFAULT 0})
 *       is {@code null} for a new aggregate, which makes Spring Data insert instead of update;</li>
 *   <li>{@code @CreatedDate Instant createdAt} and {@code @LastModifiedDate Instant updatedAt} are filled by the
 *       auditing enabled here.</li>
 * </ul>
 */
@Configuration
@EnableJdbcAuditing
class JdbcConfiguration {
}
