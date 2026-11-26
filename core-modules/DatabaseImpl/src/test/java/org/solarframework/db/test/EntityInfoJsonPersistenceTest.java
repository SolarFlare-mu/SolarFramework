package org.solarframework.db.test;

import com.google.gson.reflect.TypeToken;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.solarframework.core.util.SolarHome;
import org.solarframework.db.api.IEntityInfo;
import org.solarframework.db.spring.DatabaseConfig;
import org.solarframework.db.spring.DatabaseService;
import org.solarframework.db.spring.entity.EntityInfo;
import org.solarframework.db.test.obj.Order;
import org.solarframework.json.JSONFolder;
import org.solarframework.json.JSONItem;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@code database.json} stores each source's entities as {@code List<IEntityInfo>}. Gson 2.14 refuses to
 * instantiate an abstract class at all when reading that back, and used to throw here every time - silently
 * caught by {@code JSONItem.ReadOrCreate}, which then overwrote the real file with an empty default. This
 * pins the actual mechanism down so a future Gson upgrade, or IEntityInfo turning abstract again, fails loudly
 * in a unit test instead of quietly erasing configured data sources on the next restart.
 */
class EntityInfoJsonPersistenceTest {

    @Test
    void aListOfEntityInfoRoundTripsThroughTheSharedGsonWithoutThrowing() {
        List<IEntityInfo> original = List.of(new EntityInfo(Order.class, "test"));
        String json = JSONItem.SimpleGSON.toJson(original);

        List<IEntityInfo> read = JSONItem.SimpleGSON.fromJson(json, new TypeToken<List<IEntityInfo>>(){}.getType());

        assertEquals(1, read.size());
        assertEquals("org.solarframework.db.test.obj.Order", read.get(0).getClassName());
        assertEquals("orders", read.get(0).getTableName());
        assertFalse(read.get(0).getFields().isEmpty());
    }

    /** The import runs on every start and a failure here stops the application, so the old shared file's real shape is pinned, entities and all. */
    @Test
    void aSourceInTheOldSharedFileComesAcrossWithItsEntitiesAndDamageStaysInOneFile(@TempDir Path home) throws Exception {
        String previousHome = System.getProperty(SolarHome.PROPERTY);
        System.setProperty(SolarHome.PROPERTY, home.toString());
        SolarHome.forgetDataFolder();
        try {
            String entities = JSONItem.SimpleGSON.toJson(List.of(new EntityInfo(Order.class, "test")));
            Path old = home.resolve(DatabaseConfig.FILE);
            Files.createDirectories(old.getParent());
            Files.writeString(old, "{\"sources\":[{\"name\":\"Shop\",\"connectionString\":\"jdbc:sqlite:shop.db\",\"username\":\"u\",\"password\":\"p\",\"entities\":" + entities + "},{\"name\":\"Other\",\"connectionString\":\"jdbc:sqlite:other.db\",\"entities\":[]}]}");

            JSONFolder<DatabaseService> files = DatabaseConfig.sourceFiles().imported(DatabaseConfig.FILE, "sources");

            DatabaseService shop = files.byName("Shop");
            assertEquals("jdbc:sqlite:shop.db", shop.getConnectionString());
            assertEquals("p", shop.getPassword());
            assertEquals("orders", shop.getEntities().get(0).getTableName());
            assertFalse(shop.getEntities().get(0).getFields().isEmpty());
            assertTrue(Files.exists(home.resolve(DatabaseConfig.FILE + ".imported")));

            Files.writeString(files.fileOf("Other"), "{ not json");
            assertEquals(List.of("Shop"), files.all().stream().map(DatabaseService::getName).toList());
        } finally {
            if (previousHome == null) System.clearProperty(SolarHome.PROPERTY);
            else System.setProperty(SolarHome.PROPERTY, previousHome);
            SolarHome.forgetDataFolder();
        }
    }

    @Test
    void aDeserialisedEntityInfoThrowsRatherThanLieAboutHavingALiveClass() {
        String json = JSONItem.SimpleGSON.toJson(List.of(new EntityInfo(Order.class, "test")));
        IEntityInfo read = JSONItem.SimpleGSON.<List<IEntityInfo>>fromJson(json, new TypeToken<List<IEntityInfo>>(){}.getType()).get(0);

        assertThrows(UnsupportedOperationException.class, read::getEntityClass);
        assertThrows(UnsupportedOperationException.class, read::getTableStats);
    }
}
