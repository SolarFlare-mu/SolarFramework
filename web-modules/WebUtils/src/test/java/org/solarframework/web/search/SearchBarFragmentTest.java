package org.solarframework.web.search;

import org.junit.jupiter.api.Test;
import org.thymeleaf.context.Context;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;

// renders the fragment the way a Spring host does, since Thymeleaf refuses some expressions only at render time
class SearchBarFragmentTest {
    record Company(String name, String sector) {}

    private static String render(SearchBar<Company> bar) {
        ClassLoaderTemplateResolver resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        SpringTemplateEngine engine = new SpringTemplateEngine();
        engine.setTemplateResolver(resolver);
        return engine.process("searchbar-host", new Context(null, Map.of("bar", bar)));
    }

    @Test
    void theControlsAndTheDataComeOutBesideTheListInSortedOrder() {
        String html = render(SearchBar.of("companies", List.of(new Company("Zed", "Tech"), new Company("Ada", "Farming"))).sortBy("Name", Company::name).sortByDescending("Name, Z to A", Company::name).filterBy("Type", Company::sector));
        assertTrue(html.contains("data-sb-search"), html);
        assertTrue(html.indexOf("data-sb-search") < html.indexOf("data-sb-open"), "the Filters button comes right of the search box");
        assertTrue(html.contains("<dialog"), html);
        assertTrue(html.contains("data-sb-add-sort") && html.contains("\"label\":\"Name, Z to A\""), "two attributes to sort by, so sorts can be added: " + html);
        assertTrue(html.indexOf("<li>Ada</li>") < html.indexOf("<li>Zed</li>"), "the list is drawn in the first sort's order");
        assertTrue(html.contains("class=\"sf-sb-data\""), html);
    }

    @Test
    void withOnlyASortThereIsASortSectionAndNoFilterSection() {
        String html = render(SearchBar.of("c", List.of(new Company("A", "B"))).sortBy("Name", Company::name));
        assertTrue(html.contains("data-sb-open") && html.contains("data-sb-add-sort") && !html.contains("data-sb-add>"), html);
    }

    @Test
    void withNoFilterThereIsNoFiltersButtonOrWindow() {
        String html = render(SearchBar.of("c", List.of(new Company("A", "B"))));
        assertTrue(!html.contains("data-sb-open") && !html.contains("<dialog"), html);
    }
}
