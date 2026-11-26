package org.solarframework.web.search;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SearchBarTest {
    enum Status { PENDING, APPROVED, REMOVED }
    record Company(String name, String sector, Integer staff, boolean isOpen, Status status, LocalDate since) {}

    private static final List<Company> COMPANIES = List.of(
            new Company("zeta Ltd", "Farming", 5, true, Status.APPROVED, LocalDate.of(2026, 1, 5)),
            new Company("Alpha Ltd", "Tech", null, false, Status.PENDING, LocalDate.of(2025, 12, 31)),
            new Company("beta Ltd", "farming", 40, true, Status.APPROVED, null));

    private static String filtersOf(SearchBar<Company> bar) { // the "filters" part of the JSON, before the items
        String json = bar.getJson();
        return json.substring(json.indexOf("\"filters\""), json.indexOf("\"items\""));
    }

    @Test
    void theFirstSortOrdersTheListAndIgnoresCase() {
        SearchBar<Company> bar = SearchBar.of("companies", COMPANIES).sortBy("Name", Company::name);
        assertEquals(List.of("Alpha Ltd", "beta Ltd", "zeta Ltd"), bar.getItems().stream().map(Company::name).toList());
    }

    @Test
    void aDescendingSortKeepsItemsWithNoValueLast() {
        SearchBar<Company> bar = SearchBar.of("companies", COMPANIES).sortByDescending("Staff", Company::staff);
        assertEquals(List.of("beta Ltd", "zeta Ltd", "Alpha Ltd"), bar.getItems().stream().map(Company::name).toList());
    }

    @Test
    void aBarWithNoFilterHasNoFiltersButton() {
        assertFalse(SearchBar.of("c", COMPANIES).hasFilters());
        assertTrue(SearchBar.of("c", COMPANIES).filterBy("Open", Company::isOpen).hasFilters());
    }

    @Test
    void theTypeOfTheValueDecidesHowAFilterAsksForIt() {
        String filters = filtersOf(SearchBar.of("c", COMPANIES).filterBy("Open", Company::isOpen).filterBy("Staff", Company::staff).filterBy("Since", Company::since).filterBy("Sector", Company::sector));
        assertTrue(filters.contains("\"label\":\"Open\",\"kind\":\"boolean\""), filters);
        assertTrue(filters.contains("\"label\":\"Staff\",\"kind\":\"number\""), filters);
        assertTrue(filters.contains("\"label\":\"Since\",\"kind\":\"date\""), filters);
        assertTrue(filters.contains("\"label\":\"Sector\",\"kind\":\"choice\",\"options\":[\"Farming\",\"Tech\"]"), "each text value once, whatever its case: " + filters);
    }

    @Test
    void anEnumOffersEveryConstantEvenOneNoItemHolds() {
        String filters = filtersOf(SearchBar.of("c", COMPANIES).filterBy("Status", Company::status));
        assertTrue(filters.contains("\"kind\":\"choice\",\"options\":[\"PENDING\",\"APPROVED\",\"REMOVED\"]"), filters);
    }

    @Test
    void aTextFieldWithManyDistinctValuesIsSearchedNotPickedFrom() {
        List<Company> many = IntStream.range(0, 30).mapToObj(i -> new Company("c" + i, "s" + i, i, true, Status.PENDING, null)).toList();
        assertTrue(filtersOf(SearchBar.of("c", many).filterBy("Sector", Company::sector)).contains("\"kind\":\"text\""));
    }

    @Test
    void anItemMayHoldSeveralValuesAndTheFilterOffersEachOnce() {
        record Worker(List<String> skills) {}
        String json = SearchBar.of("w", List.of(new Worker(List.of("Welding", "Driving")), new Worker(List.of("driving")), new Worker(List.of()))).filterBy("Skill", Worker::skills).getJson();
        assertTrue(json.contains("\"kind\":\"choice\",\"options\":[\"Driving\",\"Welding\"]"), json);
        assertTrue(json.contains("\"f\":[[\"Welding\",\"Driving\"]]") && json.contains("\"f\":[[]]"), json);
    }

    @Test
    void aReloadingBarAsksTheServerSoItSendsNoItemsAndOffersNoFiltersOrSort() {
        SearchBar<Company> bar = SearchBar.of("users", COMPANIES).reloadOnKeystroke(true).endpoint("/users/{q}").filterBy("Open", Company::isOpen).sortBy("A", Company::name).sortBy("B", Company::sector);
        String json = bar.getJson();
        assertTrue(json.contains("\"reload\":true,\"endpoint\":\"/users/{q}\"") && json.contains("\"items\":[]"), json);
        assertFalse(bar.hasFilters() || bar.hasSortChoice());
    }

    @Test
    void aDateIsItsDayAndAnInstantIsReadInTheServersZone() {
        record Event(Instant at) {}
        Instant noon = LocalDate.of(2026, 3, 4).atStartOfDay(ZoneId.systemDefault()).plusHours(12).toInstant();
        String json = SearchBar.of("e", List.of(new Event(noon))).filterBy("At", Event::at).getJson();
        assertTrue(json.contains("\"f\":[\"2026-03-04\"]"), json);
    }

    @Test
    void theJsonFollowsTheListOrderAndCannotCloseItsScriptElement() {
        SearchBar<Company> bar = SearchBar.of("c", List.of(new Company("</script>\"x", "A", 1, true, Status.PENDING, null), new Company("A", "B", 2, true, Status.PENDING, null))).sortBy("Name", Company::name).searchIn(Company::name);
        String json = bar.getJson();
        assertFalse(json.contains("</script>"), json);
        assertTrue(json.contains("\"s\":\"A\",\"k\":[\"A\"]"), "the first item in the list order is the one named A: " + json);
        assertTrue(json.contains("\\u003c/script\\u003e\\\"x"), json);
    }

    @Test
    void numbersAndBooleansStayWhatTheyAreInTheJson() {
        String json = SearchBar.of("c", COMPANIES).sortBy("Staff", Company::staff).filterBy("Open", Company::isOpen).getJson();
        assertTrue(json.contains("\"k\":[5],\"f\":[true]") && json.contains("\"k\":[40],\"f\":[true]") && json.contains("\"k\":[null],\"f\":[false]"), json);
    }
}
