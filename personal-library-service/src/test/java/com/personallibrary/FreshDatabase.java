package com.personallibrary;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

/**
 * An empty database inside the JVM's shared Postgres container, for tests that need an unmigrated schema (migration
 * tests): a new database costs milliseconds, a second container several seconds. Dropped on {@link #close()}.
 */
public final class FreshDatabase implements AutoCloseable {

    private final String name = "fresh_" + UUID.randomUUID().toString().replace("-", "");

    private FreshDatabase() {
    }

    public static FreshDatabase create() throws SQLException {
        FreshDatabase database = new FreshDatabase();
        database.admin("CREATE DATABASE " + database.name);
        return database;
    }

    public String getJdbcUrl() {
        String url = AbstractIntegrationTest.POSTGRES.getJdbcUrl();
        int slash = url.indexOf('/', "jdbc:postgresql://".length());
        int query = url.indexOf('?', slash);
        return url.substring(0, slash + 1) + name + (query < 0 ? "" : url.substring(query));
    }

    public String getUsername() {
        return AbstractIntegrationTest.POSTGRES.getUsername();
    }

    public String getPassword() {
        return AbstractIntegrationTest.POSTGRES.getPassword();
    }

    @Override
    public void close() throws SQLException {
        admin("DROP DATABASE IF EXISTS " + name + " WITH (FORCE)");
    }

    private void admin(String sql) throws SQLException {
        try (Connection connection = DriverManager.getConnection(AbstractIntegrationTest.POSTGRES.getJdbcUrl(),
                getUsername(), getPassword()); Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
