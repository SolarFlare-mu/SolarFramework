package org.solarframework.db.spring;

import org.solarframework.db.api.IDatabaseManager;
import org.solarframework.db.api.IDatabaseService;
import org.solarframework.json.JSONItem;

import java.util.ArrayList;
import java.util.List;


/** Database sources as stored in `config/data/database.json`. */
class DataSourceJSON implements JSONItem<DataSourceJSON> {
    private final List<DatabaseService> sources = new ArrayList<>();

    public DataSourceJSON(IDatabaseManager manager) {
        for (IDatabaseService ds : manager.getSources()) sources.add((DatabaseService) ds);
    }

    @Override public String file() { return DatabaseConfig.FILE; }
    public List<DatabaseService> getSources() { return sources; }

}
