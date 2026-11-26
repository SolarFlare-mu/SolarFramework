# SearchAPI

`org.solarframework.mu:search-api` — full-text search, with no engine attached. The Elasticsearch implementation is [`SearchImpl`](../SearchImpl/README.md).

- **`ISearchService`** — `isAvailable`, `createIndex(index, fieldTypes)`, `deleteIndex`, `index(doc)`, `indexAll(docs)`, `delete(index, id)`, `search(query)`.
- **`dto/`** — `SearchDocument`, `SearchQuery`, `SearchResults`, `SearchHit`.
- **`SearchRegistry.SolarSearch`** — starts as **`NoSearchService`**, which answers every call harmlessly, so code that searches works unchanged on an installation with no search engine. A real service replaces it as it is built, as every registry's service does.

```java
new ElasticSearchService("http://localhost:9200");   // SolarSearch is now this one
```
