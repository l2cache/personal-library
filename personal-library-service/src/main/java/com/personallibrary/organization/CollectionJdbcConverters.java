package com.personallibrary.organization;

import java.sql.SQLException;
import java.util.List;

import com.personallibrary.shared.JdbcConverters;

import org.postgresql.util.PGobject;
import org.springframework.core.convert.converter.Converter;
import org.springframework.data.convert.ReadingConverter;
import org.springframework.data.convert.WritingConverter;
import org.springframework.stereotype.Component;

/** Stores {@link StoredCriteria} in the {@code jsonb} column {@code collection.criteria}. */
@Component
class CollectionJdbcConverters implements JdbcConverters {

    @Override
    public List<?> converters() {
        return List.of(new Write(), new Read());
    }

    @WritingConverter
    static class Write implements Converter<StoredCriteria, PGobject> {
        @Override
        public PGobject convert(StoredCriteria stored) {
            try {
                PGobject json = new PGobject();
                json.setType("jsonb");
                json.setValue(stored.json());
                return json;
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    @ReadingConverter
    static class Read implements Converter<PGobject, StoredCriteria> {
        @Override
        public StoredCriteria convert(PGobject json) {
            return StoredCriteria.read(json.getValue());
        }
    }
}
