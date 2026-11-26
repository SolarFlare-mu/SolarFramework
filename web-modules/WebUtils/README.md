# WebUtils

`org.solarframework.mu:web-utils` — small helpers for a Spring MVC + Thymeleaf host (brings `thymeleaf-layout-dialect`).

- **`WebUtils.canAccessPage(model, principal, path)`** — asks SolarERP's account classes, **by reflection**, whether the logged user may open `path`, and adds the page essentials to the model when they may. It returns `false` in a host without SolarERP's `org.solarframework.auth` classes, rather than failing to compile there.
- **`RequestLoggerInterceptor`** — prints `[METHOD] uri?query from address` for every request.

## Web elements (Thymeleaf fragments)
A host gets them by having this jar on its classpath: Spring Boot serves `static/` and Thymeleaf resolves `templates/` from any jar. **The host's security must let `/web/**` through without a login**, or the fragment loses its script, style and flags on a sign-up page.

### Phone field — `~{web/phone :: phoneInput(name, value, region, required, inputClass)}`
A country menu (flag and dial code, searchable by name or code) beside the number box. It posts the whole international number (`+23057123456`) under `name`, so the server never guesses the country. The visible box has `name` as its id (for a `<label for>`), and its `data-international` holds the same value for a page that reads fields in script. `region` is the country chosen when there is no number yet (`'MU'`); `inputClass` is the host's own input class (`'form-control'`, or `''`).
- **Validate on the server with `@ValidPhone`** (a DTO field or record component), or `Phone.isValid(raw)` for a loose parameter. An empty value passes: add `@NotBlank` when the number is required. Store `Phone.international(raw)`, the E.164 form.
- The browser refuses a number of the wrong length for its country (`setCustomValidity`); the full check (prefixes, number ranges) is libphonenumber's, on the server.
- **`Phone.regionOf` / `nationalOf`** read a stored number back into the menu and the box. One stored without `+` (typed before the field existed) is read as the fallback country, so old rows still open correctly.
- **`PhoneCountry.all()`** is the menu, built once from libphonenumber: name (`Locale.UK`), dial code, an example number for the placeholder, and the shortest and longest national lengths. Those lengths are found by trying each length with `isPossibleNumberWithReason`, **because libphonenumber keeps its metadata accessor package-private**. `json()` is that list as JSON, written by hand since no JSON library is guaranteed in a host.
- Every copy of the fragment includes `/web/phone.js`; the script runs its setup once (`window.sfPhone`) and binds each field once (`data-bound`), so two fields on one page work.
- The menu's colours follow the page; a dark host sets `--sf-phone-bg` and `--sf-phone-text`.
- **Flags** are the 4x3 SVGs of [flag-icons](https://github.com/lipis/flag-icons) 7.6.0 (MIT, licence in `static/web/flags/`), two-letter files only, about 2 MB. They are images (`<img>`), not emoji, because Windows draws no flag emoji.

### Search bar — `SearchBar<T>` and `~{web/searchbar :: searchBar(${bar})}`
A search box and a Filters button (sort and filter, in one window) over any list of items. The controller builds a `SearchBar` and puts it in the model; the page draws the controls with the fragment and draws the list itself, so **a row can look like anything** (a card, a table row, a `<details>`).
```java
model.addAttribute("bar", SearchBar.of("companies", employers)        // where the items come from: any collection, from a database, an API or a file
        .sortBy("Name", e -> e.companyName())                          // an attribute the reader can sort by, ascending to begin with; the first one orders the list as the page draws it
        .sortByDescending("Date added", e -> e.createdAt())            // another, descending to begin with. Any Comparable: text (case ignored), numbers, dates; an item with no value goes last, either way
        .filterBy("Type of company", e -> e.sector())                  // a field the Filters window can compare; no filterBy at all means no Filters button
        .filterBy("Approved", e -> e.isApproved()).filterBy("Staff", e -> e.staff()).filterBy("Since", e -> e.since())
        .placeholder("Name or town").style("form-control", "form-select")); // the host's own classes for the box and the dropdowns; none keeps the plain element
```
```html
<th:block th:replace="~{web/searchbar :: searchBar(${bar})}"></th:block>
<div th:id="${bar.id}">                                   <!-- every child of this element is one row -->
    <div th:each="e : ${bar.items}" th:text="${e.companyName()}"></div>   <!-- bar.items is in the first sort's order -->
</div>
```
- **Sorting is optional.** The window has two small sections, Filters and Sort below it, each with its own add button. With no sort line the list stays as the page drew it (the first `sortBy`'s order). **Add sort** adds a line, an attribute and Ascending / Descending, and a next one adds a level ("by age, then by name"): later lines break the ties of the earlier ones, and items still tied keep the order the page drew them in. Every line has an ×. A sort has no chip under the bar, only the count on the button.
- **The Filters button** (three lines with dots) sits right of the search box, and is drawn only when there is a `filterBy` or a `sortBy`. It opens a window where the reader adds filter lines: a field, a comparison and a value, as many as they like. Active ones show as chips under the bar, each with an ×, and a count on the button. **The type of what `filterBy` returns decides the line**, read from the values the items hold:

  | Value | Comparisons | Value asked as |
  |---|---|---|
  | `Boolean` | equals | Yes / No |
  | an `enum` | equals, not equals | every constant, shown as its `toString()`, even one no item holds |
  | text, up to 25 distinct values | equals, not equals | the values the items hold |
  | text, more than that | contains, equals | a text box |
  | `Number` | equals, at least, at most | a number box |
  | `LocalDate`, `LocalDateTime`, `Instant` | equals, before, after | a date box; an instant is read as its day in the server's time zone |

  A function may return a list (a worker's skills): the field then offers every value held by any item, and "equals" matches an item when any of its values does. An item with no value (`null`) fails every comparison except "not equals". A line left without a value filters nothing and is dropped when the window closes.
- **What the box matches** is the text the row shows, unless `searchIn(e -> e.name() + " " + e.town())` narrows it. Every word typed has to be found, in any order. Filters and search combine.
- **A dark host** sets `--sf-sb-bg` and `--sf-sb-text` for the window, which is a native `<dialog>` (Escape closes it, a click outside closes it).
- **The server writes one JSON entry per item** beside the controls (search text, sort keys, filter values, in the order of `bar.items`); the script `/web/searchbar.js` pairs it with the list's children by position. So the page must draw one child per item and nothing else inside the list. The JSON is written by hand and escapes `<`, `>` and `&`, so an item's text cannot close the script element.
- **By default everything is filtered in the browser**, so the whole list is in the page.
- **`reloadOnKeystroke(true)` + `endpoint(url)`** is the other way, for a list too long to send whole or one only the server can search: the browser filters and sorts nothing. A short pause (250 ms) after the last keystroke the script asks the endpoint (`"{q}"` in the url is replaced by the typed text, otherwise `?q=text` is added) and fires `sf-search-results` on the list element, with `event.detail.results` the JSON answer (`null` when the box is empty, nothing is asked then) and `event.detail.query`; a failed answer fires `sf-search-failed` with `event.detail.message`. **The page draws the answer itself**, and an answer that arrives after a newer question is dropped. A reloading bar has no Filters button or sort menu: the server decides. SolarERP's Accounts and Roles user searches use it:
  ```java
  SearchBar.of("userList", List.of()).reloadOnKeystroke(true).endpoint("/security/accounts/users/{q}").placeholder("Search users by username...")
  ```
  ```js
  document.getElementById('userList').addEventListener('sf-search-results', event => { users = event.detail.results ?? []; render(); });
  ```
  Not built: a reloading bar that swaps the page's own list from a re-render of the same page.
- The script binds each bar once (`data-bound`); a page that builds a bar after it loaded calls `new SearchBar(element)` itself. It moves the rows only when a sort line changes, so a `<details>` the reader opened stays open while they type.
- `searchbar.css` only lays the controls out in a wrapping row; the look comes from the host's classes through `style(...)`. The host's security must let `/web/**` through, as for the phone field.
