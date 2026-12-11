package org.solarframework.db.api;

import org.solarframework.db.api.dto.DatabaseStats;
import org.solarframework.db.api.dto.TableStats;
import org.solarframework.db.exception.DataMigrationException;
import org.solarframework.db.spring.DatabaseObject;

import java.sql.Driver;
import java.util.*;

public interface IDatabaseManager {

    void reload();

    boolean IsSingleSource();

    void verifyEntities();
    void verifyEntity(IDatabaseService ds, Class<?> C);

    void RegisterBundleObjects(Class<?> C);

    void createAllSchemasIfMissing();

    IDatabaseService makeNewSource(Set<IEntityInfo> entities);

    boolean addSource(IDatabaseService ds);

    boolean removeNonDefaultSources();

    Set<IDatabaseService> getSources();

    <T> IDatabaseService.ENTITY<T> getEntityService(Class<T> entity);

    IDatabaseService getService(String name);

    IDatabaseService getServiceByEntity(String className);

    IDatabaseService getServiceByEntity(Class<?> entity);

    IDatabaseService getDefaultService();

    <T> Optional<T> getById(String select, Class<T> clazz, Object... id);

    <T> Optional<T> getById(Class<T> clazz, Object... id);

    <T> Optional<T> getWhere(String select, Class<T> clazz, String whereClause, Object... args);

    <T> Optional<T> getWhere(Class<T> clazz, String whereClause, Object... args);

    <T> List<T> getAll(String select, Class<T> clazz);

    <T> List<T> getAll(Class<T> clazz);

    <T> List<T> getAllWhere(String select, Class<T> clazz, String whereClause, Object... args);

    <T> List<T> getAllWhere(Class<T> clazz, String whereClause, Object... args);

    <T> Set<T> getAllWhereDistinct(String select, Class<T> clazz, String whereClause, Object... args);

    <T> Set<T> getAllWhereDistinct(Class<T> clazz, String whereClause, Object... args);

    <T> int Count(Class<T> clazz);

    <T> int Count(Class<T> clazz, String whereClause, Object... args);

    <T> T getRandom(String select, Class<T> clazz);

    <T> T getRandom(Class<T> clazz);

    <T> T getRandom(String select, Class<T> clazz, String whereClause, Object... args);

    <T> T getRandom(Class<T> clazz, String whereClause, Object... args);

    void resetAllCaches();

    void resetCache(String cacheName);

    void resetCacheFor(IDBObjectService<?> dbobject);

    void resetCacheFor(DatabaseObject<?> dbobject);

    void resetCacheForClass(Class<?> dbClazz, boolean items, boolean lists);
    /** After a raw write to one table: drops the cached reads that name that table, and any that no table can be attributed to. A manager that cannot tell drops everything. */
    default void resetCacheForTable(String table) {
        resetCache("DBObject");
        resetCache("DBRow");
    }

    DatabaseStats getAllDatabaseStats();

    <T> TableStats getTableStats(Class<T> clazz);

    void setEntityClassLoaders(Map<String, ClassLoader> entityClassloaders);

    void addEntityClassLoader(String name, ClassLoader entityClassloaders);

    Map<String, ClassLoader> getEntityClassloaders();

    ClassLoader getEntityClassloader(String key);

    String getEntityClassloaderKey(ClassLoader key);

    /** The driver behind this class name, from the host or from whichever module ships it, or null when nothing carries it. */
    Driver findDriver(String driverClass);

    void requireManualAssignment(String classLoaderKey);
    boolean needsManualAssignment(String classLoaderKey);

    void LoadFromFile();
    void SaveAsFile();


    long migrate(IDatabaseService oldSource, IDatabaseService newSource, IEntityInfo entity) throws DataMigrationException;
    List<String> migrate(IDatabaseService oldSource, IDatabaseService newSource, Collection<IEntityInfo> entity) throws DataMigrationException;

}
