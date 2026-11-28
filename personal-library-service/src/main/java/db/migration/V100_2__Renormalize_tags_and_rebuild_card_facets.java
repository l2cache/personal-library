package db.migration;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.catalog.BookCardFacets;
import com.personallibrary.organization.CardFacetProjector;
import com.personallibrary.organization.Tag;
import com.personallibrary.organization.TagMerge;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * Tags written before Step 10 were identified by their lower-case name only. A tag is now identified by
 * {@link Tag#normalize} (NFKC, case and accents of Latin, Greek and Cyrillic letters folded, like an author), and
 * its label is stored in NFC. This migration gives every existing tag its new identity; tags that now have the same
 * identity are merged ({@link TagMerge}: books, provenance and rejections are combined, the oldest tag survives), and
 * then the facets of all catalog cards are rebuilt from their sources with the same code the application uses.
 */
public class V100_2__Renormalize_tags_and_rebuild_card_facets extends BaseJavaMigration {

    private record Row(UUID id, String name, String normalized, java.time.Instant createdAt) {
    }

    @Override
    public void migrate(Context context) {
        JdbcClient jdbc = JdbcClient.create(new SingleConnectionDataSource(context.getConnection(), true));
        renormalizeTags(jdbc);
        new CardFacetProjector(jdbc, new BookCardFacets(jdbc)).rebuildAll();
    }

    /** Public so a test can run it against tags written in the old form. */
    public static void renormalizeTags(JdbcClient jdbc) {
        List<Row> rows = jdbc.sql("SELECT id, name, normalized_name, created_at FROM tag")
                .query((rs, n) -> new Row(rs.getObject("id", UUID.class), rs.getString("name"),
                        rs.getString("normalized_name"), rs.getTimestamp("created_at").toInstant()))
                .list();
        Map<String, List<Row>> byIdentity = new LinkedHashMap<>();
        for (Row row : rows) {
            byIdentity.computeIfAbsent(Tag.normalize(row.name()), k -> new ArrayList<>()).add(row);
        }
        List<Object[]> updates = new ArrayList<>();
        for (Map.Entry<String, List<Row>> group : byIdentity.entrySet()) {
            List<Row> members = new ArrayList<>(group.getValue());
            members.sort(Comparator.comparing(Row::createdAt).thenComparing(Row::id));
            Row survivor = members.get(0);
            for (Row loser : members.subList(1, members.size())) {
                TagMerge.apply(jdbc, loser.id(), survivor.id());
            }
            updates.add(new Object[] {survivor.id(), Tag.displayName(survivor.name()), group.getKey()});
        }
        for (Object[] update : updates) {
            jdbc.sql("UPDATE tag SET name = :name, normalized_name = :normalized WHERE id = :id")
                    .param("id", update[0]).param("name", update[1]).param("normalized", update[2]).update();
        }
    }
}
