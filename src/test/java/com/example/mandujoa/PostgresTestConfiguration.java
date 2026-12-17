package com.example.mandujoa;

import org.springframework.boot.autoconfigure.jdbc.JdbcConnectionDetails;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * Real PostgreSQL (same major version as compose.yaml) for integration tests.
 *
 * <p>One container serves the whole test run: it starts the first time a test context needs it and
 * stops when the JVM exits (Testcontainers' Ryuk removes it). Every Spring test context connects to
 * it; the first one runs the Flyway migrations, the others find them applied. Starting one container
 * per test context made Docker Desktop stop answering once about a dozen were running.
 *
 * <p>The database is therefore shared by all test classes. Tests scope what they check to their own
 * rows (random slugs and account IDs). A test that needs an empty database says so: with
 * {@link EmptyDatabase} when its application start must see one, or by calling
 * {@link #emptyDatabase()} itself.
 */
@TestConfiguration(proxyBeanMethods = false)
public class PostgresTestConfiguration {

    /**
     * Every cached test context keeps its own connection pool open on this one database, so it allows
     * more connections than PostgreSQL's default 100 (the pools also close idle connections quickly:
     * see the surefire settings in pom.xml).
     */
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withCommand("postgres", "-c", "max_connections=300");

    static {
        POSTGRES.start();
    }

    /** Rows written by the migrations themselves; {@link #emptyDatabase()} keeps them. */
    private static final List<String> MIGRATION_TABLES = List.of("flyway_schema_history", "integration_providers");

    /**
     * Connection details rather than the container as a bean: Spring would stop a container bean when
     * its context closes, which would take the database away from every other cached context.
     */
    @Bean
    JdbcConnectionDetails postgresConnectionDetails() {
        return new JdbcConnectionDetails() {
            @Override
            public String getJdbcUrl() {
                return POSTGRES.getJdbcUrl();
            }

            @Override
            public String getUsername() {
                return POSTGRES.getUsername();
            }

            @Override
            public String getPassword() {
                return POSTGRES.getPassword();
            }
        };
    }

    /**
     * Deletes every row other tests wrote: all tables but the migration history and the provider rows
     * the migrations insert. Before the first migration there are no tables, and nothing to delete.
     */
    public static void emptyDatabase() {
        try (Connection connection = POSTGRES.createConnection(""); Statement statement = connection.createStatement()) {
            List<String> tables = new ArrayList<>();
            try (var rs = statement.executeQuery("SELECT tablename FROM pg_tables WHERE schemaname = 'public' ORDER BY tablename")) {
                while (rs.next()) {
                    if (!MIGRATION_TABLES.contains(rs.getString(1))) tables.add('"' + rs.getString(1) + '"');
                }
            }
            if (!tables.isEmpty()) statement.execute("TRUNCATE " + String.join(", ", tables) + " RESTART IDENTITY CASCADE");
        } catch (SQLException e) {
            throw new IllegalStateException("Could not empty the test database", e);
        }
    }

    /**
     * For a test whose application start must find an empty database (the bootstrap owner, the demo
     * seeder): {@code @ContextConfiguration(initializers = PostgresTestConfiguration.EmptyDatabase.class)}.
     * It runs before the context starts, and also gives the test a context of its own.
     */
    public static class EmptyDatabase implements ApplicationContextInitializer<ConfigurableApplicationContext> {
        @Override
        public void initialize(ConfigurableApplicationContext context) {
            emptyDatabase();
        }
    }
}
