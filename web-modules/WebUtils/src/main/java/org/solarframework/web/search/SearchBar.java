package org.solarframework.web.search;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collector;
import java.util.stream.Collectors;
import java.util.stream.Stream;

// A search box and a Filters window (sort and filter) over any list of items. The page puts one in its model and draws it with
// ~{web/searchbar :: searchBar(${bar})}; the page itself draws the list, one element per item of getItems(), inside an element whose id is getId().
public final class SearchBar<T> {
    private static final int MOST_CHOICES = 25; // a text field with more distinct values than this is searched, not picked from

    // how a value is asked for in the Filters window, and which comparisons it offers
    private enum Kind { CHOICE, BOOLEAN, NUMBER, DATE, TEXT }

    private record Sort<T>(String label, Function<T, ? extends Comparable<?>> key, boolean isDescending) {
        @SuppressWarnings({"unchecked", "rawtypes"})
        int compare(T a, T b) { // an item with no value goes last whichever way the list runs
            Object x = key.apply(a), y = key.apply(b);
            if (x == null || y == null) return x == y ? 0 : x == null ? 1 : -1;
            int order = x instanceof String s ? s.compareToIgnoreCase((String) y) : ((Comparable) x).compareTo(y);
            return isDescending ? -order : order;
        }
    }
    private record Filter<T>(String label, Function<T, ?> value) {}

    private final String id;
    private final List<T> source;
    private final List<Sort<T>> sorts = new ArrayList<>();
    private final List<Filter<T>> filters = new ArrayList<>();
    private Function<T, String> searchText; // null: the search reads whatever the item's row shows
    private String placeholder = "Search", emptyMessage = "Nothing matches that search.", inputClass = "", selectClass = "", endpoint = "";
    private boolean isReloading; // true: the server answers each keystroke, so the browser filters and sorts nothing

    private SearchBar(String id, Collection<T> items) {
        this.id = id;
        this.source = List.copyOf(items);
    }

    public static <T> SearchBar<T> of(String id, Collection<T> items) { // id is also the id of the page's list element
        return new SearchBar<>(id, items);
    }

    public SearchBar<T> searchIn(Function<T, String> text) { // what the box matches, when the row shows more than should be searched
        this.searchText = text;
        return this;
    }
    public <K extends Comparable<? super K>> SearchBar<T> sortBy(String label, Function<T, K> key) { // an attribute to sort by, ascending to begin with; the reader can turn it round. The first one sorts the list as the page draws it
        sorts.add(new Sort<>(label, key, false));
        return this;
    }
    public <K extends Comparable<? super K>> SearchBar<T> sortByDescending(String label, Function<T, K> key) { // the same, descending to begin with (a date, newest first)
        sorts.add(new Sort<>(label, key, true));
        return this;
    }
    public SearchBar<T> filterBy(String label, Function<T, ?> value) { // a field the Filters window can compare; its type decides how: true/false, an enum's constants, a number, a date, or text
        filters.add(new Filter<>(label, value));
        return this;
    }
    public SearchBar<T> reloadOnKeystroke(boolean on) { // true: each keystroke (after a short pause) asks endpoint(...) and hands the JSON answer to the page; the bar then has no filters or sort menu, the server decides
        this.isReloading = on;
        return this;
    }
    public SearchBar<T> endpoint(String url) { // where a reloading bar asks: "{q}" in it is replaced by the typed text, otherwise "?q=text" is added
        this.endpoint = url;
        return this;
    }
    public SearchBar<T> placeholder(String text) {
        this.placeholder = text;
        return this;
    }
    public SearchBar<T> emptyMessage(String text) {
        this.emptyMessage = text;
        return this;
    }
    public SearchBar<T> style(String inputClass, String selectClass) { // the host's own classes ('form-control', 'form-select'); none keeps the plain element
        this.inputClass = inputClass;
        this.selectClass = selectClass;
        return this;
    }


    public String getId() { return id; }
    public String getPlaceholder() { return placeholder; }
    public String getEmptyMessage() { return emptyMessage; }
    public String getInputClass() { return inputClass; }
    public String getSelectClass() { return selectClass; }
    public boolean hasFilters() { return !filters.isEmpty() && !isReloading; } // without one, there is no Filters button
    public boolean hasSort() { return !sorts.isEmpty() && !isReloading; } // the window then offers ascending and descending
    public boolean hasSortChoice() { return sorts.size() > 1 && !isReloading; } // and, with two or more, which attribute to sort by
    public boolean hasWindow() { return hasFilters() || hasSort(); } // the Filters button and window hold both the filters and the sort
    public List<String> getSortLabels() { return sorts.stream().map(Sort::label).toList(); }

    public List<T> getItems() { // in the order of the first sort; the page draws one row per item, in this order
        List<T> ordered = new ArrayList<>(source);
        if (!sorts.isEmpty()) ordered.sort(sorts.getFirst()::compare);
        return ordered;
    }

    public String getJson() { // what the script needs, one entry per item in getItems() order; written by hand since a host may have no JSON library
        String sortList = sorts.stream().map(s -> "{\"label\":" + quote(s.label()) + ",\"desc\":" + s.isDescending() + "}").collect(array());
        String filterList = filters.stream().map(this::describe).collect(array());
        String itemList = (isReloading ? Stream.<T>empty() : getItems().stream()).map(this::entry).collect(array());
        return "{\"id\":" + quote(id) + ",\"reload\":" + isReloading + ",\"endpoint\":" + quote(endpoint) + ",\"sorts\":" + sortList + ",\"filters\":" + filterList + ",\"items\":" + itemList + "}";
    }

    private static Collector<CharSequence, ?, String> array() { return Collectors.joining(",", "[", "]"); }

    private String describe(Filter<T> filter) { // the field's label, its kind, and the values a choice offers
        List<Object> values = source.stream().<Object>map(filter.value()).filter(Objects::nonNull).flatMap(v -> v instanceof Collection<?> many ? many.stream() : Stream.of(v)).filter(Objects::nonNull).toList(); // an item may hold several values (its skills)
        Kind kind = kindOf(values);
        String options = (kind == Kind.CHOICE ? optionsOf(values) : List.<String>of()).stream().map(SearchBar::quote).collect(array());
        return "{\"label\":" + quote(filter.label()) + ",\"kind\":\"" + kind.name().toLowerCase() + "\",\"options\":" + options + "}";
    }

    private static Kind kindOf(List<Object> values) {
        if (values.isEmpty()) return Kind.TEXT;
        if (values.stream().allMatch(Boolean.class::isInstance)) return Kind.BOOLEAN;
        if (values.stream().allMatch(Number.class::isInstance)) return Kind.NUMBER;
        if (values.stream().allMatch(v -> dayOf(v) != null)) return Kind.DATE;
        if (values.stream().allMatch(Enum.class::isInstance)) return Kind.CHOICE;
        return values.stream().map(Object::toString).distinct().count() <= MOST_CHOICES ? Kind.CHOICE : Kind.TEXT;
    }

    private static List<String> optionsOf(List<Object> values) { // every constant of an enum, even one no item holds; otherwise the values the items hold
        if (values.getFirst() instanceof Enum<?> first) return Arrays.stream(first.getDeclaringClass().getEnumConstants()).map(Object::toString).toList();
        TreeSet<String> options = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        values.stream().map(Object::toString).filter(v -> !v.isBlank()).forEach(options::add);
        return List.copyOf(options);
    }

    private String entry(T item) { // the item's search text, its sort keys and its filter values, in the order they were declared
        String text = searchText == null ? "null" : quote(searchText.apply(item));
        String keys = sorts.stream().map(s -> keyOf(s.key().apply(item))).collect(array());
        String values = filters.stream().map(f -> valueOf(f.value().apply(item))).collect(array());
        return "{\"s\":" + text + ",\"k\":" + keys + ",\"f\":" + values + "}";
    }

    private static String keyOf(Object key) { // numbers stay numbers so the script sorts them as numbers; everything else sorts as text
        return key == null ? "null" : key instanceof Number ? key.toString() : quote(key.toString());
    }

    private static String valueOf(Object value) { // a boolean and a number stay what they are; a date is its day, "2026-11-20", which compares as text; an enum is its name as shown
        if (value == null) return "null";
        if (value instanceof Collection<?> many) return many.stream().map(SearchBar::valueOf).collect(Collectors.joining(",", "[", "]"));
        if (value instanceof Boolean || value instanceof Number) return value.toString();
        LocalDate day = dayOf(value);
        return quote(day == null ? value.toString() : day.toString());
    }

    private static LocalDate dayOf(Object value) { // the day of a LocalDate, LocalDateTime or Instant (read in the server's time zone), or null when the value is not a date
        return switch (value) {
            case LocalDate day -> day;
            case LocalDateTime time -> time.toLocalDate();
            case Instant instant -> instant.atZone(ZoneId.systemDefault()).toLocalDate();
            default -> null;
        };
    }

    private static String quote(String text) { // < > & and the line separators are escaped so the JSON can sit inside a <script> element
        if (text == null) return "null";
        StringBuilder out = new StringBuilder("\"");
        for (char c : text.toCharArray()) {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> out.append(c < 0x20 || c == '<' || c == '>' || c == '&' || c == ' ' || c == ' ' ? String.format("\\u%04x", (int) c) : String.valueOf(c));
            }
        }
        return out.append('"').toString();
    }
}
