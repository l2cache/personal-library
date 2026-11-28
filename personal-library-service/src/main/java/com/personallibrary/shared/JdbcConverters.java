package com.personallibrary.shared;

import java.util.List;

/**
 * How a module teaches Spring Data JDBC to store a type of its own (for example a value object kept as {@code jsonb}):
 * it declares one bean of this type returning its converters ({@code @ReadingConverter} / {@code @WritingConverter}
 * annotated {@code Converter}s). {@link JdbcConfiguration} collects every such bean, so no module edits another's
 * configuration. A contributor MUST NOT depend on beans that need the data source (it is created while the JDBC
 * mapping is being configured).
 */
public interface JdbcConverters {

    List<?> converters();
}
