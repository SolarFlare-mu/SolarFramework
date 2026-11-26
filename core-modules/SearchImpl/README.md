# SearchImpl

`org.solarframework.mu:search-impl` — [`SearchAPI`](../SearchAPI/README.md) over Elasticsearch's REST API. Only Gson and SLF4J on the classpath: no Elasticsearch client library.

- **`ElasticSearchService`** — `new ElasticSearchService(node)` takes the node's base URL (a trailing `/` is dropped) and puts itself in `SearchRegistry.SolarSearch`. `ElasticQuery` builds the request body from a `SearchQuery`; `ElasticResponse` reads the answer back into `SearchResults`.
- **`SearchConfig`** (`search.spring`) — the Spring way in: an `ISearchService` bean from `solar.search.node`. **With no node set, the bean is the registry's `NoSearchService`**, as `AIConfig` seeds no service without a URL. `spring-context` is optional, so a plugin does not have to carry Spring.
- **`Search_PlainMain`** (under `src/test`) — the no-context setup in one line; needs a node on `localhost:9200`.

Tests: 5 classes need no node. `ElasticSearchServiceLiveTest` needs a running ES node and runs only with `-Plive`.
