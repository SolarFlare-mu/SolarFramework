package org.solarframework.db.test;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.hibernate.stat.Statistics;
import org.solarframework.db.spring.DatabaseService;
import org.solarframework.db.test.obj.User;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.solarframework.db.spring.DatabaseRegistry.SolarDBManager;

/** A raw statement is one atomic change, so it must commit, say how many rows it changed, and bind a null, a text and a timestamp as it always did, whatever way the source takes it to the database. */
@SolarH2Test
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class NativeUpdateTest {

    @BeforeAll void createSchema() {
        SolarDBManager.createAllSchemasIfMissing();
        SolarDBManager.verifyEntities();
    }

    @Test void aRawUpdateCommitsAndCountsTheRowsItChanged() {
        new User(31L, "Before", "a@example.com").Upsert();
        assertEquals(1, SolarDBManager.getServiceByEntity(User.class).doUpdate("UPDATE user SET Name = ? WHERE ID = ?", "After", 31L));
        assertEquals("After", SolarDBManager.getById(User.class, 31L).orElseThrow().getName());
        assertEquals(0, SolarDBManager.getServiceByEntity(User.class).doUpdate("UPDATE user SET Name = ? WHERE ID = ?", "Nobody", 999_999L));
    }

    @Test void aRawUpdateOpensNoTransaction() { // each transaction is an autocommit switch and a commit on top of the statement: 3 round trips more, 570 ms to a database 190 ms away
        new User(33L, "Once", "o@example.com").Upsert();
        Statistics stats = ((DatabaseService) SolarDBManager.getServiceByEntity(User.class)).getSessionFactory().getStatistics();
        stats.setStatisticsEnabled(true);
        stats.clear();
        SolarDBManager.getServiceByEntity(User.class).doUpdate("UPDATE user SET Name = ? WHERE ID = ?", "Twice", 33L);
        assertEquals(0, stats.getTransactionCount());
        assertEquals("Twice", SolarDBManager.getById(User.class, 33L).orElseThrow().getName());
    }

    @Test void aNullAndATimestampAreBoundAsTypedValues() {
        new User(32L, "Typed", "t@example.com").Upsert();
        Instant stamp = Instant.parse("2026-12-11T10:15:30Z");
        assertEquals(1, SolarDBManager.getServiceByEntity(User.class).doUpdate("UPDATE user SET Email = ?, UpdatedAt = ? WHERE ID = ?", null, stamp, 32L));
        User read = SolarDBManager.getById(User.class, 32L).orElseThrow();
        assertNull(read.getEmail());
        assertEquals(stamp, read.getUpdatedAt());
    }
}
