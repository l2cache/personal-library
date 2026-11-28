package com.personallibrary.storage;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collection;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;

import com.personallibrary.shared.UuidV7;

import org.postgresql.PGConnection;
import org.postgresql.largeobject.LargeObject;
import org.postgresql.largeobject.LargeObjectManager;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Stores PDFs as PostgreSQL large objects. Content is only ever moved in fixed-size buffers, never held in memory.
 */
@Service
public class PdfBlobStore {

    private static final int BUFFER_SIZE = 128 * 1024;

    private final DataSource dataSource;
    private final JdbcClient jdbc;
    private final TransactionTemplate readTx;

    public PdfBlobStore(DataSource dataSource, JdbcClient jdbc, PlatformTransactionManager transactionManager) {
        this.dataSource = dataSource;
        this.jdbc = jdbc;
        this.readTx = new TransactionTemplate(transactionManager);
        this.readTx.setReadOnly(true);
    }

    /**
     * Streams {@code in} into a new large object while computing size and SHA-256. Joins the caller's transaction
     * (required: the large-object API needs one), so rolling it back removes the object.
     *
     * @throws BlobTooLargeException  when more than {@code maxBytes} bytes arrive (the limit itself is allowed)
     * @throws DuplicateBlobException when a blob with the same SHA-256 exists or is being committed concurrently
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public BlobInfo store(InputStream in, long maxBytes) throws IOException {
        MessageDigest digest = newDigest();
        long size = 0;
        Connection connection = DataSourceUtils.getConnection(dataSource);
        try {
            LargeObjectManager manager = connection.unwrap(PGConnection.class).getLargeObjectAPI();
            long oid = manager.createLO(LargeObjectManager.READWRITE);
            try (LargeObject lo = manager.open(oid, LargeObjectManager.WRITE)) {
                byte[] buffer = new byte[BUFFER_SIZE];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    size += n;
                    if (size > maxBytes) {
                        throw new BlobTooLargeException(maxBytes);
                    }
                    digest.update(buffer, 0, n);
                    lo.write(buffer, 0, n);
                }
            }
            String sha256 = HexFormat.of().formatHex(digest.digest());
            Optional<UUID> existing = jdbc.sql("SELECT id FROM pdf_blob WHERE sha256 = ?").param(sha256)
                    .query(UUID.class).optional();
            if (existing.isPresent()) {
                throw new DuplicateBlobException(sha256, existing.get());
            }
            UUID id = UuidV7.generate();
            try {
                jdbc.sql("INSERT INTO pdf_blob (id, oid, size_bytes, sha256) VALUES (?, ?, ?, ?)")
                        .params(id, oid, size, sha256).update();
            } catch (DuplicateKeyException e) {
                // A concurrent upload of the same content committed first; the caller rolls back.
                throw new DuplicateBlobException(sha256, null);
            }
            return new BlobInfo(id, size, sha256);
        } catch (SQLException e) {
            throw new IOException("Large object access failed", e);
        } finally {
            DataSourceUtils.releaseConnection(connection, dataSource);
        }
    }

    public Optional<BlobInfo> find(UUID id) {
        return Optional.ofNullable(findAll(List.of(id)).get(id));
    }

    public Optional<BlobInfo> findBySha256(String sha256) {
        return jdbc.sql("SELECT id, size_bytes, sha256 FROM pdf_blob WHERE sha256 = ?").param(sha256)
                .query((rs, row) -> new BlobInfo(rs.getObject("id", UUID.class), rs.getLong("size_bytes"),
                        rs.getString("sha256").trim()))
                .optional();
    }

    public Map<UUID, BlobInfo> findAll(Collection<UUID> ids) {
        Map<UUID, BlobInfo> result = new HashMap<>();
        if (ids.isEmpty()) {
            return result;
        }
        jdbc.sql("SELECT id, size_bytes, sha256 FROM pdf_blob WHERE id = ANY (?)")
                .param(ids.toArray(UUID[]::new))
                .query((rs, row) -> new BlobInfo(rs.getObject("id", UUID.class), rs.getLong("size_bytes"),
                        rs.getString("sha256").trim()))
                .list().forEach(info -> result.put(info.id(), info));
        return result;
    }

    /** Streams the whole PDF into {@code out}. */
    public void read(UUID id, OutputStream out) throws IOException {
        read(id, 0, Long.MAX_VALUE, out);
    }

    /**
     * Streams {@code length} bytes starting at {@code offset} (fewer if the object ends earlier) into {@code out},
     * seeking inside the large object. Runs in its own read-only transaction unless one is active.
     */
    public void read(UUID id, long offset, long length, OutputStream out) throws IOException {
        try {
            readTx.executeWithoutResult(status -> {
                try {
                    copyRange(id, offset, length, out);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }

    private void copyRange(UUID id, long offset, long length, OutputStream out) throws IOException {
        long oid = jdbc.sql("SELECT oid FROM pdf_blob WHERE id = ?").param(id).query(Long.class).optional()
                .orElseThrow(() -> new IOException("No stored PDF " + id));
        Connection connection = DataSourceUtils.getConnection(dataSource);
        try {
            LargeObjectManager manager = connection.unwrap(PGConnection.class).getLargeObjectAPI();
            try (LargeObject lo = manager.open(oid, LargeObjectManager.READ)) {
                if (offset > 0) {
                    lo.seek64(offset, LargeObject.SEEK_SET);
                }
                byte[] buffer = new byte[BUFFER_SIZE];
                long remaining = length;
                while (remaining > 0) {
                    int n = lo.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                    if (n <= 0) {
                        break;
                    }
                    out.write(buffer, 0, n);
                    remaining -= n;
                }
            }
        } catch (SQLException e) {
            throw new IOException("Large object access failed", e);
        } finally {
            DataSourceUtils.releaseConnection(connection, dataSource);
        }
    }

    private static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
