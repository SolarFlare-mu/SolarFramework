package org.solarframework.db.test;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.solarframework.db.api.IDatabaseService;
import org.solarframework.db.api.dto.Row;
import org.solarframework.db.test.obj.User;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.solarframework.db.spring.DatabaseRegistry.SolarDBManager;

/** A raw write names one table, so only the cached reads that name that table, or that no table can be attributed to, may go: the rest are what keeps a page redrawn after a save from reading everything again over a slow link. */
@SolarH2Test
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TableCacheResetTest {
    private IDatabaseService db;

    @BeforeAll void createSchema() {
        SolarDBManager.createAllSchemasIfMissing();
        SolarDBManager.verifyEntities();
        db = SolarDBManager.getServiceByEntity(User.class);
        new User(41L, "Ann", "ann@example.com").Upsert();
        new User(42L, "Bob", "bob@example.com").Upsert();
        new User(43L, "Cy", "cy@example.com").Upsert();
        new User(44L, "Di", "di@example.com").Upsert();
    }

    private static String firstOf(List<Row> rows) { return String.valueOf(rows.getFirst().getColumns().values().iterator().next()); } // the one column asked for, whatever case the database spells it in
    private String nameOf(long id) { return firstOf(db.doQueryAll("SELECT Name FROM user WHERE ID = ?", id)); }
    private String lengthOf(long id) { return firstOf(db.doQueryAll("SELECT ABS(LENGTH(Name)) AS Shown FROM user WHERE ID = ?", id)); } // ABS is not one of the databases' functions this class vouches for
    private String emailOf(long id) { return firstOf(db.doQueryAll("SELECT Email FROM user WHERE ID = ?", id)); }
    private void changeBehindTheCache(String column, String value, long id) { db.doUpdate("UPDATE user SET " + column + " = ? WHERE ID = ?", value, id); }

    @Test void aReadNamingTheWrittenTableIsDroppedAndOneNamingAnotherTableStays() {
        assertEquals("Ann", nameOf(41L));
        changeBehindTheCache("Name", "Anna", 41L);
        assertEquals("Ann", nameOf(41L), "the cached answer is served until something drops it");
        SolarDBManager.resetCacheForTable("orders"); // another table was written
        assertEquals("Ann", nameOf(41L), "a read of user stays cached when orders was written");
        SolarDBManager.resetCacheForTable("user");
        assertEquals("Anna", nameOf(41L), "and goes when user itself was written");
    }

    @Test void theTableNameIsMatchedAsAWholeWordInAnyCase() {
        assertEquals("bob@example.com", emailOf(42L));
        changeBehindTheCache("Email", "bob@new.example.com", 42L);
        SolarDBManager.resetCacheForTable("use"); // part of a name is not the table
        assertEquals("bob@example.com", emailOf(42L));
        SolarDBManager.resetCacheForTable("USER");
        assertEquals("bob@new.example.com", emailOf(42L));
    }

    @Test void aReadCallingAFunctionThatIsNotTheDatabasesOwnIsDroppedOnAnyWrite() { // it could read a table its text never names
        assertEquals("2", lengthOf(43L));
        changeBehindTheCache("Name", "Cyrus", 43L);
        assertEquals("2", lengthOf(43L), "served from the cache until a write drops it");
        SolarDBManager.resetCacheForTable("orders");
        assertEquals("5", lengthOf(43L));
    }

    @Test void noTableNamedMeansEverythingGoes() {
        assertEquals("Di", nameOf(44L));
        changeBehindTheCache("Name", "Dina", 44L);
        SolarDBManager.resetCacheForTable(" ");
        assertEquals("Dina", nameOf(44L));
    }
}
