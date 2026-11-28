package com.personallibrary.organization;

import java.sql.SQLException;
import java.util.List;

import com.personallibrary.catalog.CatalogCriteria;

import org.postgresql.util.PGobject;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.data.convert.ReadingConverter;
import org.springframework.data.convert.WritingConverter;
import org.springframework.data.jdbc.repository.config.AbstractJdbcConfiguration;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stores {@link CatalogCriteria} in a {@code jsonb} column as its versioned JSON form (only non-empty components, sets
 * sorted). Reading goes through the criteria's tolerant reader: unknown properties are ignored and a missing version is
 * version 1. This is the one place that registers converters for the Spring Data JDBC mapping.
 */
@Configuration
class CriteriaJsonConverters extends AbstractJdbcConfiguration {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Override
    protected List<?> userConverters() {
        return List.of(new Write(), new Read());
    }

    @WritingConverter
    static class Write implements Converter<CatalogCriteria, PGobject> {
        @Override
        public PGobject convert(CatalogCriteria criteria) {
            try {
                PGobject json = new PGobject();
                json.setType("jsonb");
                json.setValue(JSON.writeValueAsString(criteria));
                return json;
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    @ReadingConverter
    static class Read implements Converter<PGobject, CatalogCriteria> {
        @Override
        public CatalogCriteria convert(PGobject json) {
            return JSON.readValue(json.getValue(), CatalogCriteria.class);
        }
    }
}
