package dev.rakorth.windlass;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class FlywayMigrationTests {
    private final String schema = "migration_" + UUID.randomUUID().toString().replace("-", "");
    private final PGSimpleDataSource source = new PGSimpleDataSource();

    @BeforeEach
    void createSchema() {
        source.setUrl(System.getProperty("spring.datasource.url"));
        source.setUser(System.getProperty("spring.datasource.username"));
        source.setPassword(System.getProperty("spring.datasource.password"));
        new JdbcTemplate(source).execute("CREATE SCHEMA " + schema);
        source.setCurrentSchema(schema);
    }

    @AfterEach
    void dropSchema() {
        new JdbcTemplate(source).execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
    }

    private Flyway flyway() {
        return Flyway.configure().dataSource(source).load();
    }

    @Test
    void createsFreshDatabaseAndDoesNotReapplyMigrationsOnRestart() {
        assertEquals(2, flyway().migrate().migrationsExecuted);
        var jdbc = new JdbcTemplate(source);
        jdbc.update("INSERT INTO notifications (id, title, description, notification_source, received_on, metadata_map) VALUES ('new', 'Hello', '', 'CI', '2026-01-01T00:00:00Z', '{}')");
        assertEquals(1, jdbc.queryForObject("SELECT unread FROM notifications", Integer.class));
        assertEquals("{}", jdbc.queryForObject("SELECT external_links FROM notifications", String.class));
        jdbc.update("UPDATE notifications SET unread = 0");
        assertEquals(0, flyway().migrate().migrationsExecuted);
        assertEquals(0, jdbc.queryForObject("SELECT unread FROM notifications", Integer.class));
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history", Integer.class));
        assertTrue(flyway().validateWithResult().validationSuccessful);
    }

    @Test
    void upgradesVersionOneDatabaseWithoutChangingNotifications() {
        assertEquals(1, Flyway.configure().dataSource(source).target("1").load().migrate().migrationsExecuted);
        var jdbc = new JdbcTemplate(source);
        jdbc.update("INSERT INTO notifications VALUES ('keep', 'Saved', 'Description', 'CI', '2026-01-01T00:00:00Z', '{\"nested\":{\"value\":1}}', '{\"Build\":\"https://example.com\"}', 0)");
        var before = jdbc.queryForMap("SELECT * FROM notifications");
        assertEquals(1, flyway().migrate().migrationsExecuted);
        var after = jdbc.queryForMap("SELECT * FROM notifications");
        assertTrue(after.containsKey("external_id"));
        assertNull(after.remove("external_id"));
        assertEquals(before, after);
        assertTrue(flyway().validateWithResult().validationSuccessful);
    }

    @Test
    void externalIdIsUniquePerSourceButOptional() {
        flyway().migrate();
        var jdbc = new JdbcTemplate(source);
        String insert = "INSERT INTO notifications (id, title, description, notification_source, received_on, metadata_map, external_id) VALUES (?, 'T', '', ?, '2026-01-01T00:00:00Z', '{}', ?)";
        jdbc.update(insert, "a", "CI", null);
        jdbc.update(insert, "b", "CI", null);
        jdbc.update(insert, "c", "CI", "build-1");
        jdbc.update(insert, "d", "Email", "build-1");
        assertThrows(org.springframework.dao.DuplicateKeyException.class, () -> jdbc.update(insert, "e", "CI", "build-1"));
    }
}
