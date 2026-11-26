package org.solarframework.search.spring;

import org.solarframework.search.ISearchService;
import org.solarframework.search.elastic.ElasticSearchService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import static org.solarframework.search.spring.SearchRegistry.SolarSearch;

/**
 * The Spring way in. A node is used only when {@code solar.search.node} is set, as {@code AIConfig} seeds a service
 * only when its URL is: a host that says nothing about search keeps {@code NoSearchService} rather than one pointing
 * at a machine nobody promised was there.
 */
@Configuration
public class SearchConfig {
    @Bean
    public ISearchService solarSearch(@Value("${solar.search.node:#{null}}") String node) {
        return node == null ? SolarSearch : new ElasticSearchService(node);
    }
}
