package org.solarframework.search.spring;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.solarframework.search.NoSearchService;
import org.solarframework.search.elastic.ElasticSearchService;

import static org.junit.jupiter.api.Assertions.*;
import static org.solarframework.search.spring.SearchRegistry.SolarSearch;

class SearchConfigTest {
    @AfterEach void reset() { SearchRegistry.SolarSearch = new NoSearchService(); }

    @Test void noNodeKeepsTheNoOpService() {
        assertInstanceOf(NoSearchService.class, new SearchConfig().solarSearch(null));
        assertInstanceOf(NoSearchService.class, SolarSearch);
    }

    @Test void aNodeBuildsTheElasticServiceAndRegistersIt() {
        ElasticSearchService es = (ElasticSearchService) new SearchConfig().solarSearch("http://127.0.0.1:1/");
        assertEquals("http://127.0.0.1:1", es.node());
        assertSame(es, SearchRegistry.SolarSearch);
    }
}
