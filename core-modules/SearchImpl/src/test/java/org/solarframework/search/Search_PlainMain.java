package org.solarframework.search;

import org.solarframework.search.dto.SearchDocument;
import org.solarframework.search.dto.SearchQuery;
import org.solarframework.search.elastic.ElasticSearchService;

import java.util.List;
import java.util.Map;

import static org.solarframework.search.spring.SearchRegistry.SolarSearch;

/**
 * Search with no application context anywhere - building the service is the whole of the setup, which is what a
 * plugin carrying this module does too. Needs an Elasticsearch node on localhost:9200.
 */
public class Search_PlainMain {

    static void main(String[] args) throws InterruptedException {
        new ElasticSearchService("http://localhost:9200");
        if (!SolarSearch.isAvailable()) { System.out.println("No Elasticsearch node on localhost:9200."); return; }
        SolarSearch.createIndex("plain-demo", Map.of("title", "text"));
        SolarSearch.index(new SearchDocument("plain-demo", "1", Map.of("title", "Solar framework")));
        Thread.sleep(1500); // a node makes new documents searchable on its next refresh, once a second by default
        SolarSearch.search(SearchQuery.of("plain-demo", "solar", List.of("title"))).hits().forEach(h -> System.out.println(h.id() + "  " + h.score() + "  " + h.source()));
        SolarSearch.deleteIndex("plain-demo");
    }
}
