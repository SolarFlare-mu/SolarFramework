package org.solarframework.db.spring;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.github.classgraph.ClassInfo;
import io.github.classgraph.ScanResult;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OneToOne;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.solarframework.core.util.StringUtils;
import org.solarframework.db.api.*;
import org.solarframework.db.api.dto.DatabaseStats;
import org.solarframework.db.api.dto.TableStats;
import org.solarframework.db.exception.DataMigrationException;
import org.solarframework.db.spring.entity.DBInstanceService;
import org.solarframework.db.spring.entity.EntityIdentity;
import org.solarframework.db.spring.entity.EntityInfo;
import org.solarframework.db.spring.transaction.DatabaseUtils;
import org.solarframework.db.spring.transaction.JpaSourceRegistrar;
import org.solarframework.json.JSONFolder;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.sql.Date;
import java.sql.Driver;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.solarframework.core.util.ClassUtils.*;
import static org.solarframework.db.spring.entity.DBInstanceService.*;
import static org.solarframework.db.spring.DatabaseConfig.defaultConnectionString;
import static org.solarframework.db.spring.DatabaseObject.*;
import static org.solarframework.db.spring.DatabaseRegistry.DefaultDBService;
import static org.solarframework.db.spring.DatabaseRegistry.SolarDBManager;

/**
 * {@link IDatabaseManager} over one or more {@link DatabaseService} sources.
 * <p>Not a Spring bean: the stack has to run where there is no application context at all, so
 * {@code new DatabaseManager(source)} is the whole of the setup for a plain application, and
 * {@link DatabaseConfig} is what a Spring host scans to get the same object as a bean. With no context
 * there are no per-source JPA beans, so {@code @Transactional} can never bind and every read and write
 * takes the SessionFactory path - which is the ordinary path anyway.
 */
public class DatabaseManager implements IDatabaseManager {
    private static final Logger log = LoggerFactory.getLogger(DatabaseManager.class);

    @JsonIgnore
    private transient final Map<String, ClassLoader> entityClassloaders = new HashMap<>(Map.of("app", Thread.currentThread().getContextClassLoader()));
    @JsonIgnore
    private transient final Map<String, Driver> drivers = new ConcurrentHashMap<>();
    @JsonIgnore
    private transient final Set<String> manualClassLoaders = new HashSet<>();
    @JsonIgnore
    private transient final Set<IDatabaseService> storedDataSources = new HashSet<>();
    @JsonIgnore
    private transient final CacheManager dbCacheManager;
    @JsonIgnore
    private transient List<DatabaseObject<?>> bundleObjects;
    @JsonIgnore
    private transient Instant Cooldown = Instant.now().minusSeconds(5);
    @JsonIgnore
    private transient final ConfigurableApplicationContext context;

    /** The no-context way in: name a source, hand it over, and the registry statics are filled exactly as they are under Spring. */
    public DatabaseManager(DatabaseService defaultService) {
        this(DatabaseConfig.databaseCaches(), defaultService, null);
    }
    public DatabaseManager(CacheManager dbCacheManager, DatabaseService defaultService, ConfigurableApplicationContext context) {
        defaultConnectionString = defaultService.getConnectionString();
        this.dbCacheManager = dbCacheManager;
        this.context = context;
        defaultService.setDbCacheManager(dbCacheManager);
        defaultService.setManager(this);
        addSource(defaultService);
        DefaultDBService = defaultService;
        SolarDBManager = this;
        reload();
    }

    /** Used by DatabaseService#getJpaBeans to lazily build its own JPA beans on first real use. Null when the manager was built with no application context, which is what makes that build skippable. */
    ConfigurableApplicationContext getContext() {
        return context;
    }

    public CacheManager getDbCacheManager() {
        return dbCacheManager;
    }

    public void reload() {
        if (Instant.now().isAfter(Cooldown)) {
            Cooldown = Instant.now().plusSeconds(5);
            DBInstanceService.clearFieldCaches();
            TableNames.clear();
            DatabaseService.clearLazySelects();
            serviceCache.clear();
            entityServiceCache.clear();
            AffectedBy.clear(); // derived from what is registered, which is exactly what this method changes
            resetAllCaches();

            if (IsSingleSource()) {
                if (entityClassloaders.isEmpty()) entityClassloaders.put("app", Thread.currentThread().getContextClassLoader());
                DatabaseUtils.scanEntitiesOfLoaders(new HashSet<>(entityClassloaders.values()), classes -> {
                    // one source means everything found belongs to it, bar what is placed by hand - which keeps the placement it already has
                    Set<IEntityInfo> found = getDefaultService().getEntities().stream().filter(IEntityInfo::isPlacedByHand).collect(Collectors.toSet());
                    classes.stream().map((c) -> new EntityInfo(c, getEntityClassloaderKey(c.getClassLoader()))).filter(e -> !e.isPlacedByHand()).forEach(found::add);
                    getDefaultService().setEntities(found);
                });
            } else {
                for (IDatabaseService ds : getSources()) {
                    ds.reload();
                }
            }
            scanBundleContainers();
        }
    }

    public boolean IsSingleSource() {
        return getSources().size() == 1;
    }

    public void verifyEntities() {
        for (IDatabaseService ds : storedDataSources) {
            DatabaseStats stats = ds.getDatabaseStats();
            log.info("Verifying entities for [{}] - {} Tables - {} Views - {} Rows", ds.getName(), stats.totalTables, stats.totalViews, stats.totalRows);
            for (Class<?> C : ds.getEntitiesClasses()) verifyEntity(ds, C);
        }
    }
    public void verifyEntity(IDatabaseService ds, Class<?> C) {
        try {
            Constructor<?> constructor = C.getDeclaredConstructor();
            constructor.setAccessible(true);
            if (ds.getMissingEntitiesClasses().contains(C)) {
                log.error("Entity [{}] is registered for [{}] but is missing from the database.", C.getName(), ds.getName());
            } else if (constructor.newInstance() instanceof DatabaseObject<?>) {
                IEntityInfo outOfDate = ds.getUpdatableEntities().stream().filter(e -> e.getEntityClass() == C).findFirst().orElse(null);
                if (outOfDate != null) {
                    log.warn("Entity [{}] is registered for [{}] but needs to be updated: {}.", C.getName(), ds.getName(), outOfDate.getSchemaMismatch());
                } else {
                    log.info("Entity [{}] is registered for [{}].", C.getName(), ds.getName());
                    RegisterBundleObjects(C);
                }
                warnAboutCrossSourceRelations(ds, C);
            } else {
                log.error("Entity class [{}] is NOT CHILD of DatabaseObject<>.", C.getName());
            }
        } catch (NoSuchMethodException e) {
            log.error("{} does not have a default constructor.", C.getName());
        } catch (Exception e) {
            log.error("Could not verify entity [{}] for [{}].", C.getName(), ds.getName(), e);
        }
    }

    /**
     * A OneToMany/ManyToOne/OneToOne/ManyToMany pointing at an entity registered for a different data source
     * can never be resolved by a real SQL join - they are different connections, possibly different database
     * engines entirely - and a write spanning both is not covered by either source's own transaction. Single
     * source setups can never trigger this (getServiceByEntity always resolves to the one source there), so
     * it only fires once a second source is actually registered.
     */
    private void warnAboutCrossSourceRelations(IDatabaseService ds, Class<?> C) {
        for (Class<?> c = C; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (!(f.isAnnotationPresent(OneToMany.class) || f.isAnnotationPresent(ManyToOne.class)
                        || f.isAnnotationPresent(OneToOne.class) || f.isAnnotationPresent(ManyToMany.class))) continue;
                Class<?> target = Collection.class.isAssignableFrom(f.getType()) ? getGenericOf(f, 0) : f.getType();
                if (target == null) continue;
                IDatabaseService targetService = getServiceByEntity(target);
                if (targetService != null && targetService != ds) {
                    log.warn("Entity [{}] field [{}] relates to [{}], which is registered for a different data source ([{}] vs [{}]) - cross-source relations cannot be resolved by a real SQL join and are not covered by either source's transactions.",
                            C.getName(), f.getName(), target.getName(), ds.getName(), targetService.getName());
                }
            }
        }
    }

    public void RegisterBundleObjects(Class<?> C) {
        for (Object item : bundleObjects.stream().filter(bo -> bo.getClass() == C).toList())
            if (item instanceof DatabaseObject<?> i)
                i.Upsert();
    }

    public IDatabaseService makeNewSource(Set<IEntityInfo> entities) {
        DatabaseService ds = new DatabaseService(dbCacheManager);
        ds.setManager(this);
        ds.setEntities(entities);
        return ds;
    }

    public void createAllSchemasIfMissing() {
        for (IDatabaseService ds : storedDataSources) {
            ds.createSchemaIfMissing(ds.getEntitiesClasses());
        }
    }

    /** A source built by hand rather than by Spring arrives with null credentials, which used to throw here rather than being refused like any other incomplete source. */
    public boolean addSource(IDatabaseService ds) {
        if (StringUtils.isBlank(ds.getConnectionString()) || StringUtils.isBlank(ds.getName()) || StringUtils.isBlank(ds.getPassword()) || StringUtils.isBlank(ds.getUsername()) || getSources().stream().anyMatch(d -> d.getConnectionString().equalsIgnoreCase(ds.getConnectionString()) || d.getName().equals(ds.getName()))) return false;
        if (getDefaultService() != null && ds.isDefault()) return false;
        storedDataSources.add(ds);
        // No JPA registration here on purpose - DatabaseService#getJpaBeans builds it lazily on first real
        // use, so adding many sources (plugin-driven consumers can add several) stays cheap for the common
        // case of a source nothing ever opens a transaction against.
        return true;
    }
    public boolean removeNonDefaultSources() {
        return getSources().removeIf(ds -> {
            if (!ds.isDefault()) {
                ds.reload();
                if (ds instanceof DatabaseService concrete) JpaSourceRegistrar.unregister(concrete, context);
            }
            return !ds.isDefault();
        });
    }
    /** Spring's inferred destroy method for the bean. The JPA beans go first: unregister reads them off the source, and close() below is what nulls them. */
    public void close() {
        log.info("Closing database manager with {} data source(s)", getSources().size());
        for (IDatabaseService ds : getSources()) if (ds instanceof DatabaseService concrete) {
            JpaSourceRegistrar.unregister(concrete, context);
            concrete.close();
        }
    }
    public Set<IDatabaseService> getSources() {
        return storedDataSources;
    }


    public <T> IDatabaseService.ENTITY<T> getEntityService(Class<T> entity) {
        return new DatabaseService.ENTITY<>(entity, IsSingleSource() ? getDefaultService() : getServiceByEntity(entity));
    }

    public IDatabaseService getService(String name) {
        if (IsSingleSource()) return getDefaultService();
        return getSources().stream().filter(ds -> ds.getName().equalsIgnoreCase(name)).findFirst().orElse(null);
    }
    public IDatabaseService getServiceByEntity(String className) {
        if (IsSingleSource()) return getDefaultService();
        return getSources().stream().filter(ds -> ds.getEntities().stream().anyMatch(e -> e.getClassName().equals(className))).findFirst().orElse(DefaultDBService);
    }
    public IDatabaseService getServiceByEntity(Class<?> entity) {
        return getServiceByEntity(entity.getName());
    }

    public IDatabaseService getDefaultService() {
        return getSources().stream().filter(IDatabaseService::isDefault).findFirst().orElse(null);
    }



    // ====== SHORT CUTS ======

    public <T> Optional<T> getById(String select, Class<T> clazz, Object... id) {
        return getServiceByEntity(clazz).getById(select, clazz, id);
    }
    public <T> Optional<T> getById(Class<T> clazz, Object... id) {
        return getServiceByEntity(clazz).getById(clazz, id);
    }

    public <T> Optional<T> getWhere(String select, Class<T> clazz, String whereClause, Object... args) {
        return getServiceByEntity(clazz).getWhere(select, clazz, whereClause, args);
    }
    public <T> Optional<T> getWhere(Class<T> clazz, String whereClause, Object... args) {
        return getServiceByEntity(clazz).getWhere(clazz, whereClause, args);
    }

    public <T> List<T> getAll(String select, Class<T> clazz) {
        return getServiceByEntity(clazz).getAll(select, clazz);
    }
    public <T> List<T> getAll(Class<T> clazz) {
        return getServiceByEntity(clazz).getAll(clazz);
    }
    public <T> List<T> getAllWhere(String select, Class<T> clazz, String whereClause, Object... args) {
        return getServiceByEntity(clazz).getAllWhere(select, clazz, whereClause, args);
    }
    public <T> List<T> getAllWhere(Class<T> clazz, String whereClause, Object... args) {
        return getServiceByEntity(clazz).getAllWhere(clazz, whereClause, args);
    }
    public <T> Set<T> getAllWhereDistinct(String select, Class<T> clazz, String whereClause, Object... args) {
        return getServiceByEntity(clazz).getAllWhereDistinct(select, clazz, whereClause, args);
    }
    public <T> Set<T> getAllWhereDistinct(Class<T> clazz, String whereClause, Object... args) {
        return getServiceByEntity(clazz).getAllWhereDistinct(clazz, whereClause, args);
    }

    public <T> int Count(Class<T> clazz) {
        return getServiceByEntity(clazz).Count(clazz);
    }
    public <T> int Count(Class<T> clazz, String whereClause, Object... args) {
        return getServiceByEntity(clazz).Count(clazz, whereClause, args);
    }

    public <T> T getRandom(String select, Class<T> clazz) {
        return getServiceByEntity(clazz).getRandom(select, clazz);
    }
    public <T> T getRandom(Class<T> clazz) {
        return getServiceByEntity(clazz).getRandom(clazz);
    }
    public <T> T getRandom(String select, Class<T> clazz, String whereClause, Object... args) {
        return getServiceByEntity(clazz).getRandom(select, clazz, whereClause, args);
    }
    public <T> T getRandom(Class<T> clazz, String whereClause, Object... args) {
        return getServiceByEntity(clazz).getRandom(clazz, whereClause, args);
    }

    /** Drops instance identity too: after this, a read of a row you already hold builds a new object instead of refreshing yours. */
    public void resetAllCaches() {
        dbCacheManager.getCacheNames().forEach(c -> dbCacheManager.getCache(c).clear());
        EntityIdentity.clear();
    }
    public void resetCache(String cacheName) {
        Cache cache = dbCacheManager.getCache(cacheName);
        if (cache != null) cache.clear();
    }

    public void resetCacheFor(IDBObjectService<?> dbobject) {
        resetCacheFor(dbobject.getDBObject());
    }
    public void resetCacheFor(DatabaseObject<?> dbobject) {
        Cache cache = dbCacheManager.getCache("DBObject");
        if (cache == null) return;
        com.github.benmanes.caffeine.cache.Cache<Object, Object> nativeCache = (com.github.benmanes.caffeine.cache.Cache<Object, Object>) cache.getNativeCache();
        nativeCache.asMap().forEach((key, cacheItem) -> {
            if (cacheItem instanceof Optional<?> optV && optV.isPresent() && optV.get() instanceof DatabaseObject<?> inCache) {
                if (inCache.getHashedIdentifier().contains(dbobject.getHashedIdentifier())) {
                    copyObject(inCache, dbobject);
                }
            } else if (cacheItem instanceof Collection<?> itemList) {
                if (itemList.isEmpty()) cache.evict(key);
                for (Object element : itemList) {
                    if (element instanceof DatabaseObject<?> inCache) {
                        if (inCache.getHashedIdentifier().contains(dbobject.getHashedIdentifier())) {
                            copyObject(inCache, dbobject);
                        }
                    }
                }
            }
        });
    }
    /**
     * The entity class names a write to a given class invalidates. Memoised because the reflection behind it
     * used to run <i>per element of every cached list, on every write</i> - a mass refresh made that quadratic,
     * and walking every value also kept every cached object hot so nothing could age out. Cleared by
     * {@link #reload()}, which is the only thing that changes what is registered.
     */
    private final Map<Class<?>, Set<String>> AffectedBy = new ConcurrentHashMap<>();

    public void resetCacheForClass(Class<?> dbClazz, boolean items, boolean lists) {
        if (!items && !lists) return;
        resetCache("DBRow"); // every Row entry is ownerless, so "drop the ones a write affects" is the whole cache - clear it outright rather than walk it
        dropCachedObjectsOf(dbClazz, items, lists);
    }

    /** Functions the databases ship with, which read nothing but their arguments: a query calling any other function (a stored one) may read tables its text never names. */
    private static final Set<String> BUILT_IN_FUNCTIONS = Set.of("COUNT", "SUM", "MIN", "MAX", "AVG", "COALESCE", "IFNULL", "NULLIF", "GREATEST", "LEAST", "NOW", "CURRENT_TIMESTAMP", "CURDATE", "DATE", "DATE_ADD", "DATE_SUB", "DATEDIFF", "TIMESTAMPDIFF", "SUBSTRING", "SUBSTR", "TRIM", "LOWER", "UPPER", "CONCAT", "LENGTH", "ROUND", "CAST", "IF", "VALUES", "IN", "AND", "OR", "NOT", "ON", "AS", "EXISTS", "WHERE", "FROM", "JOIN", "SELECT", "SET", "INTO", "LIMIT", "OVER", "FOR");
    private static final Pattern CALL = Pattern.compile("([A-Za-z_][A-Za-z0-9_]*)\\s*\\(");

    /**
     * After a raw write to one table. A cached Row read is dropped when its SQL names that table, or when it calls a
     * function that is not one of the databases' own (it may read the table without naming it); every other Row read
     * stays, so a page that redraws after a save starts warm. That is the whole point: a read that misses the cache
     * costs two round trips to the database, which is 400 ms to a remote one, and after any write the page used to
     * make all of them. A read through a view that sits over the table is the one case the text cannot show; it lives
     * at most five minutes, the time a Row entry is held.
     */
    @Override
    public void resetCacheForTable(String table) {
        String name = table == null ? "" : table.trim().replace("`", "").toLowerCase();
        if (name.isEmpty()) {
            resetCache("DBObject");
            resetCache("DBRow");
            return;
        }
        Pattern names = Pattern.compile("(?<![A-Za-z0-9_])`?" + Pattern.quote(name) + "`?(?![A-Za-z0-9_])", Pattern.CASE_INSENSITIVE);
        dropCachedRowsWhere(sql -> names.matcher(sql).find() || callsAStoredFunction(sql));
        Class<?> entity = getSources().stream().flatMap(ds -> ds.getEntitiesClasses().stream()).filter(c -> name.equalsIgnoreCase(DatabaseObject.getTableName(c))).findFirst().orElse(null);
        if (entity == null) resetCache("DBObject"); // a table no entity names: nothing says what its cached objects hold
        else dropCachedObjectsOf(entity, true, true);
    }
    private static boolean callsAStoredFunction(String sql) {
        Matcher call = CALL.matcher(sql);
        while (call.find()) if (!BUILT_IN_FUNCTIONS.contains(call.group(1).toUpperCase())) return true;
        return false;
    }
    private void dropCachedRowsWhere(Predicate<String> goes) {
        Cache cache = dbCacheManager.getCache("DBRow");
        if (cache == null) return;
        com.github.benmanes.caffeine.cache.Cache<Object, Object> nativeCache = (com.github.benmanes.caffeine.cache.Cache<Object, Object>) cache.getNativeCache();
        nativeCache.asMap().keySet().removeIf(key -> {
            String[] parts = key.toString().split("\\|", 6); // <connection>|<owner>|<shape>|<type>|<sql>|<args>
            return parts.length < 6 || goes.test(parts[4]); // not a key this class wrote: drop it rather than keep something unattributable
        });
    }

    private void dropCachedObjectsOf(Class<?> dbClazz, boolean items, boolean lists) {
        Cache cache = dbCacheManager.getCache("DBObject");
        if (cache == null) return;
        Set<String> affected = AffectedBy.computeIfAbsent(dbClazz, c -> {
            Set<String> names = getSources().stream().flatMap(ds -> ds.getEntitiesClasses().stream()).distinct().filter(e -> isAffectedByChangeOf(e, c)).map(Class::getName).collect(Collectors.toCollection(HashSet::new));
            names.add(c.getName()); // a class read through an unregistered root (or written before the scan ran) still invalidates itself
            return names;
        });
        com.github.benmanes.caffeine.cache.Cache<Object, Object> nativeCache = (com.github.benmanes.caffeine.cache.Cache<Object, Object>) cache.getNativeCache();
        nativeCache.asMap().entrySet().removeIf(en -> {
            Object v = en.getValue(); // single results are cached wrapped in Optional (see DatabaseService.doQuery)
            if (v == null || (v instanceof Optional<?> o && o.isEmpty()) || (v instanceof Collection<?> col && col.isEmpty())) return true;
            String key = en.getKey().toString();
            int a = key.indexOf('|'), b = a < 0 ? -1 : key.indexOf('|', a + 1);
            if (b < 0) return true; // not a key this class wrote - drop it rather than keep something unattributable
            String owner = key.substring(a + 1, b);
            if (owner.isEmpty()) return true;
            if (!affected.contains(owner)) return false;
            int c = key.indexOf('|', b + 1);
            return "one".equals(c < 0 ? "" : key.substring(b + 1, c)) ? items : lists;
        });
    }

    /**
     * A cached entry is stale after a write to {@code changed} when it holds that class itself, or when either
     * side declares a mapped association to the other — loaded relations (e.g. User.orders) embed the other
     * entity's rows inside the cached object.
     */
    private boolean isAffectedByChangeOf(Class<?> cached, Class<?> changed) {
        return isClassRelated(cached, changed) || hasRelationTo(cached, changed) || hasRelationTo(changed, cached);
    }

    private boolean hasRelationTo(Class<?> from, Class<?> to) {
        for (Class<?> c = from; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (!(f.isAnnotationPresent(OneToMany.class) || f.isAnnotationPresent(ManyToOne.class)
                        || f.isAnnotationPresent(OneToOne.class) || f.isAnnotationPresent(ManyToMany.class))) continue;
                Class<?> target = Collection.class.isAssignableFrom(f.getType()) ? getGenericOf(f, 0) : f.getType();
                if (isClassRelated(target, to)) return true;
            }
        }
        return false;
    }

    @Cacheable(value = "DBData", key = "'ALLDBSTATISTICS'", unless = "#result == null", cacheManager = "databaseCacheManager")
    public DatabaseStats getAllDatabaseStats() {
        DatabaseStats full = new DatabaseStats();
        for (IDatabaseService ds : getSources()) {
            try {
                DatabaseStats stats = ds.getDatabaseStats();
                full.totalRows += stats.totalRows;
                full.totalTables += stats.totalTables;
                full.totalViews += stats.totalViews;
                full.tableNames.addAll(stats.tableNames);
                full.viewNames.addAll(stats.viewNames);
                return stats;
            } catch (Exception ignored) {
                log.warn("Unable to get databse stats for {}", ds.getName());
            }
        }
        return full;
    }
    public <T> TableStats getTableStats(Class<T> clazz) {
        return getServiceByEntity(clazz).getTableStats(getTableName(clazz));
    }

    public void setEntityClassLoaders(Map<String, ClassLoader> entityClassloaders) {
        this.entityClassloaders.clear();
        this.entityClassloaders.putAll(entityClassloaders);
    }
    public void addEntityClassLoader(String name, ClassLoader entityClassloaders) {
        this.entityClassloaders.put(name, entityClassloaders);
    }
    public Map<String, ClassLoader> getEntityClassloaders() {
        return entityClassloaders;
    }
    public ClassLoader getEntityClassloader(String key) {
        return entityClassloaders.get(key);
    }
    public String getEntityClassloaderKey(ClassLoader key) {
        return entityClassloaders.entrySet().stream().filter(e -> Objects.equals(e.getValue(), key)).findFirst().map(Map.Entry::getKey).orElse(null);
    }
    /** A plugin's classloader is a child of this one, so a driver shipped in a jar is unreachable by name here and is built through the loaders the plugins registered instead. */
    public Driver findDriver(String driverClass) {
        Driver known = drivers.get(driverClass);
        if (known != null) return known;
        for (ClassLoader loader : entityClassloaders.values()) {
            try {
                Driver built = (Driver) loader.loadClass(driverClass).getDeclaredConstructor().newInstance();
                drivers.put(driverClass, built);
                return built;
            } catch (Exception ignored) { }
        }
        return null;
    }
    /** Marks a classloader whose entities are placed on a data source by hand only - nothing here is ever swept onto the default source, so a table designed after the platform was installed lands in the database its owner picks. */
    public void requireManualAssignment(String classLoaderKey) {
        manualClassLoaders.add(classLoaderKey);
    }
    public boolean needsManualAssignment(String classLoaderKey) {
        return manualClassLoaders.contains(classLoaderKey);
    }

    private void scanBundleContainers() {
        bundleObjects = new ArrayList<>();
        if (entityClassloaders.isEmpty()) entityClassloaders.put("app", Thread.currentThread().getContextClassLoader());
        try (ScanResult scanResult = DatabaseUtils.scannerOf(entityClassloaders.values()).scan()) {
            for (ClassInfo classInfo : scanResult.getClassesImplementing(BundleEntities.class).stream().toList()) {
                Constructor<?> cons = classInfo.loadClass().getDeclaredConstructor();
                cons.setAccessible(true);
                if (cons.newInstance() instanceof BundleEntities BE && BE.bundleEntities() != null && BE.bundleEntities().get() != null) {
                    bundleObjects.addAll(BE.bundleEntities().get());
                }
            }
        } catch (Exception _) {}
    }



    @Override public void LoadFromFile() {
        JSONFolder<DatabaseService> files = DatabaseConfig.sourceFiles().imported(DatabaseConfig.FILE, "sources");
        List<DatabaseService> readSources = files.all();
        if (readSources.stream().noneMatch(IDatabaseService::isDefault)) { // only the default is rebuilt: the other files are untouched, so damage to one source never costs the rest
            log.warn("The default database source was not found, writing it again.");
            files.save((DatabaseService) getDefaultService());
            readSources = files.all();
        }

        DatabaseService defaultSource = readSources.stream().filter(IDatabaseService::isDefault).findFirst().orElseThrow();
        List<DatabaseService> otherSources = readSources.stream().filter((IDatabaseService s) -> !s.isDefault()).toList();

        getDefaultService().setEntities(defaultSource.getEntities());
        removeNonDefaultSources();
        for (DatabaseService ds : otherSources) {
            ds.setManager(this);
            ds.setDbCacheManager(dbCacheManager);
            addSource(ds);
        }

        Cooldown = Instant.now().minusSeconds(1);
        reload();
        log.info("Loaded {} data source(s)", getSources().size());
    }
    @Override public void SaveAsFile() {
        if (getSources().isEmpty()) {
            log.error("Failed to write data source file, no database sources found.");
        } else if (getSources().stream().filter(IDatabaseService::isDefault).count() != 1) {
            log.warn("Failed to write data source file, none or multiple default database sources found.");
        } else {
            DatabaseConfig.sourceFiles().saveAll(getSources().stream().map(DatabaseService.class::cast).toList());
        }
    }




    private static final int BATCH = 500;

    /**
     * Migrates a single entity's table from the old source to the new one.
     *
     * @return number of rows copied
     * @throws DataMigrationException if the copy fails; target changes for this table are rolled back
     */
    public long migrate(IDatabaseService ioldSource, IDatabaseService inewSource, IEntityInfo entity) throws DataMigrationException {
        DatabaseService oldSource = (DatabaseService) ioldSource;
        DatabaseService newSource = (DatabaseService) inewSource;
        var stats = entity.getTableStats();
        String table = stats.getTableName();
        try {
            List<String> cols = stats.getColumnNames();
            List<String> pks = stats.getColumns().stream().filter(TableStats.Column::isPrimaryKey).map(TableStats.Column::getName).toList();
            String orderBy = String.join(", ", pks.isEmpty() ? cols : pks);
            String colList = String.join(", ", cols);
            String select = "SELECT " + colList + " FROM " + table + " ORDER BY " + orderBy + " LIMIT ? OFFSET ?";
            String insert = "INSERT INTO " + table + " (" + colList + ") VALUES ("
                    + cols.stream().map(c -> "?").collect(Collectors.joining(", ")) + ")";

            JdbcTemplate from = oldSource.getJdbcTemplate();
            JdbcTemplate to = newSource.getJdbcTemplate();

            log.info("Migrating table '{}' ({} -> {})", table, oldSource.getName(), newSource.getName());
            Long copied = newSource.getTransactionTemplate().execute(status -> {
                long offset = 0;
                List<Map<String, Object>> rows;
                do {
                    rows = from.queryForList(select, BATCH, offset);
                    if (!rows.isEmpty()) {
                        Set<String> temporal = entity.getTableStats().getTimeColumns();
                        to.batchUpdate(insert, rows, BATCH, (ps, row) -> {
                            int i = 1;
                            for (String c : cols) {
                                Object v = row.get(c);
                                ps.setObject(i++, temporal.contains(c.toLowerCase()) ? normalize(v) : v);
                            }
                        });
                    }

                    offset += rows.size();
                } while (rows.size() == BATCH);
                return offset;
            });
            log.info("Migrated {} rows of '{}'", copied, table);
            return copied != null ? copied : 0;
        } catch (Exception ex) {
            log.error("Migration failed for table '{}', target rolled back", table, ex);
            throw new DataMigrationException(table, ex);
        } finally {
            oldSource.reload();
            newSource.reload();
        }
    }

    /**
     * Migrates several entities, parents first so foreign key constraints hold.
     * Stops at the first failure; already-migrated tables remain on the target.
     *
     * @return classNames of successfully migrated entities
     */
    public List<String> migrate(IDatabaseService oldSource, IDatabaseService newSource, Collection<IEntityInfo> entities) throws DataMigrationException {
        List<String> migrated = new ArrayList<>();
        for (IEntityInfo entity : insertOrder(entities)) {
            migrate(oldSource, newSource, entity);
            migrated.add(entity.getClassName());
        }
        return migrated;
    }

    /** Orders entities so ManyToOne/OneToOne targets are inserted before their dependents. */
    private List<IEntityInfo> insertOrder(Collection<IEntityInfo> entities) {
        Map<String, IEntityInfo> byName = new HashMap<>();
        for (IEntityInfo e : entities) byName.put(e.getClassName(), e);
        List<IEntityInfo> ordered = new ArrayList<>();
        Set<String> done = new HashSet<>();
        for (IEntityInfo e : entities) visit(e, byName, done, ordered, new HashSet<>());
        return ordered;
    }

    private void visit(IEntityInfo e, Map<String, IEntityInfo> byName, Set<String> done, List<IEntityInfo> out, Set<String> path) {
        if (done.contains(e.getClassName()) || !path.add(e.getClassName())) return; // path guard breaks cycles
        for (IEntityInfo.Relation r : e.getRelations()) {
            IEntityInfo dep = byName.get(r.getForeignClassName());
            if (dep != null && ("ManyToOne".equals(r.getRelationType()) || "OneToOne".equals(r.getRelationType())))
                visit(dep, byName, done, out, path);
        }
        done.add(e.getClassName());
        out.add(e);
    }


    private static Object normalize(Object v) {
        return switch (v) {
            case null -> null;
            case Instant i -> Timestamp.from(i);
            case OffsetDateTime o -> Timestamp.from(o.toInstant());
            case ZonedDateTime z -> Timestamp.from(z.toInstant());
            case LocalDateTime l -> Timestamp.valueOf(l);
            case LocalDate d -> Date.valueOf(d);          // DATE columns
            case LocalTime t -> Time.valueOf(t);          // TIME columns
            case Long epoch -> new Timestamp(epoch);      // SQLite INTEGER storage
            case String s -> parseTemporal(s);
            default -> v;
        };
    }
    private static Object parseTemporal(String s) {
        try { return Timestamp.from(Instant.parse(s)); }                    // ...Z
        catch (Exception e1) { /* fall through */ }
        try { return Timestamp.valueOf(LocalDateTime.parse(s)); }           // ISO, no zone
        catch (Exception e2) { /* fall through */ }
        try { return Timestamp.valueOf(s); }                                // "2026-07-04 00:22:08"
        catch (Exception e3) { return s; }                                  // let the driver decide
    }
}
