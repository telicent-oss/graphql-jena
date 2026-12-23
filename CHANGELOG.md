# GraphQL Extensions for Apache Jena

# 0.12.5
- Performance improvements:
  - Graph searches now pass `types-only=true` to the Search API's `/documents/uri-search` endpoint, so that the
    Search API only considers documents that have types.  Untyped documents, such as the content documents for ingested files, can never be graph nodes,
    but the Search API paged past every one of them that outscored the entities first: on a 1M-document test index a
    search fell from about 6.1 s to 0.54 s, with the same results.  With Search API authentication disabled, untyped
    documents could also use up the requested limit and leave a search with few or no nodes; that is fixed too.
    Search API versions without the parameter ignore it.
  - The `SEARCH_API_USE_FAST_GRAPH_SEARCH` environment variable/system property has been removed.
    Graph searches always use the `/documents/uri-search` endpoint, which has been the default since it was added,
    and no longer fall back to the general `/documents` endpoint.  The `searchType` and `typeFilter` arguments of
    `search` and `searchWithMetadata` are kept for compatibility but, as with the default before, are ignored.
  - Telicent Graph Schema relationship counts (`relCounts`) no longer build and hold the full list of a node's
    relationships for the rest of the request only to count it: the count is taken as the relationships are read,
    unless another field of the request has already built the list.  A request that counts the relationships of many
    hub nodes, as a page of relationships with their counts does, no longer holds every hub's relationships until it
    ends; over TDB2 this is what ran out of heap at 64 concurrent clients on a 100M quad dataset. (TC-787)
- New features:
  - Added bounded `neighbourhood`, `shortestPath` and `allPaths` queries to the Traversal and Telicent Graph schemas,
    backed by a shared dataset-based search. `allPaths` lists simple paths shortest first, or with `shortestOnly`
    only the shortest ones. Results retain statement graph identity and distinguish exhausted search budgets from
    missing paths. Traversal uses the caller's dataset without bypassing visibility filters.
  - Added the SPARQL property functions `path:shortest`, `path:all`, `path:allShortest` and `path:neighbourhood`
    (`http://telicent.io/path#`), registered by the Fuseki module, which run the same searches over the query's own
    dataset. See [Neighbourhoods and paths](docs/exploration.md).
    SPARQL callers can select a named graph with `path:graph <IRI>` and request trailing status and limit-reason
    outputs to retain partial results; calls without status now reject all truncation, including `MAX_PATHS`.
  - Added the optional `GraphAccess` interface in `graphql-jena-core`, through which a store can count and page a
    node's relationships in its own engine.  A store that supports it places an implementation in the dataset's
    context under `GraphAccess.SYMBOL`; the Telicent Graph Schema's relationship count and relationship fetchers then
    use it when a request's filters allow.  An implementation is only used for a dataset it says it supports
    (`GraphAccess.supports()`), so a wrapper that filters what callers may see, e.g. by security labels, is never
    bypassed by the implementation of the store beneath it.  Datasets without one, including TDB2 and in-memory
    datasets, behave exactly as before.  See [Graph Access](docs/graph-access.md). (TC-787)


# 0.12.4

- Telicent Graph Schema fixes:
    - GraphQL union-view fetchers now return repeated RDF types, literal properties and relationships once when the
      same triple is present in several named graphs.  Relationship counts and type facets now use the same semantics.
    
# 0.12.3

- Code quality improvements:
    - SonarQube analysis added to the build via the `sonar-maven-plugin`, with the internal benchmarks module excluded
      from analysis (CORE-1473)
    - A large number of SonarQube issues addressed across all modules.  These changes are internal only, no public APIs or behaviour were changed
- Build improvements:
    - Improvements to build process to reduce size and remove unnecessary components.
    - Various build and test dependencies upgraded to latest available

# 0.12.2

- Build improvements:
    - Maven Central plugin changed to `waitUntil` the `validated` rather than the `published` state to avoid builds
      timing out due to Maven Central load/outages
    - Apache Commons IO upgraded to 2.22.0
    - Apache Jena upgraded to 6.1.0
    - GraphQL upgraded to 26.0
    - Jackson upgraded to 2.21.3
    - JWT Servlet Auth upgraded to 4.1.0
    - SLF4J upgraded to 2.0.18
    - Smart Caches Core upgraded to 0.38.0
    - Various build and test dependencies upgraded to latest available

# 0.12.0

- Telicent Graph Schema improvements:
    - Various internal improvements to the GraphQL fetchers to cache potentially shared information and reduce 
      unnecessary duplicate calls to the underlying Jena `DatasetGraph`
- Build improvements:
    - Smart Caches Core upgraded to 0.36.3
    - Jetty upgraded to 12.1.7

# 0.11.1

- Build improvements:
    - Jackson upgraded to 2.21.2
    - Jetty upgraded to 12.1.6
    - JWT Servlet Auth upgraded to 4.0.1
    - Mockito upgraded to 5.23.0
    - Smart Caches Core upgraded to 0.36.2
    - Various build and test dependencies upgraded to latest available

# 0.11.0

- Build improvements:
    - **BREAKING** Minimum Java version is now 21
    - Apache Commons IO upgraded to 2.21.0
    - Apache Commons FileUpload upgraded to 2.0.0-M5
    - Apache Jena upgraded to 6.0.0
    - GraphQL upgraded to 25.0
    - Jackson upgraded to 2.21.1
    - JWT Servlet Auth upgraded to 4.0.0
    - Logback upgraded to 1.5.32
    - Smart Caches Core upgraded to 0.36.1
    - Various build and test dependencies upgraded to latest available

# 0.10.8

- Build Improvements:
    - Airline upgraded to 3.2.0
    - Apache Jena upgraded to 5.6.0
    - Logback upgraded to 1.5.20

# 0.10.7

- Build Improvements:
    - GraphQL Java upgraded to 24.3
    - JWT Servlet Auth upgraded to 2.0.1
    - Logback upgraded to 1.5.19
    - Smart Caches Core upgraded to 0.30.1
    - Various build and test dependencies upgraded to latest available

# 0.10.6

- Build Improvements:
    - Apache Commons IO upgraded to 2.20.0
    - GraphQL Java upgraded to 24.2
    - Jackson upgraded to 2.20.0
    - Jersey upgraded to 3.1.11
    - JSON Smart upgraded to 2.6.0
    - JWT Servlet Auth upgraded to 2.0.0
    - Smart Caches Core upgraded to 0.29.5
    - Various build and test dependencies upgraded to latest available

# 0.10.5

- Build Improvements:
    - Switch to new Maven Central publishing process
    - Upgraded Apache Jena to 5.5.0
    - Upgraded Jackson to 2.19.2
    - Upgraded JWT Servlet Auth to 1.0.3

# 0.10.4

- Build Improvements:
    - Apache Commons FileUpload upgraded to 2.0.0-M4
    - Airline upgraded to 3.1.0
    - Jackson upgraded to 2.19.1
    - Test dependencies upgraded to latest available

# 0.10.3

- Telicent Graph Schema improvements:
    - Added several new arguments to the fields of the `RelFacetInfo` type:
          - Added `typeFilter` argument to the `types` field
          - Added `predicateFilter` argument to the `predicates` field
          - Added `nodeFilter` argument to both fields
    - This allows restricting computed facets in line with how `inRels`/`outRels`, and they `relCounts` may already be
      restricted.
- Build Improvements:
    - Upgraded Apache Commons BeanUtils to 1.11.0
    - Upgraded GraphQL Java to 24.1
    - Upgraded Smart Caches Core to 0.29.1

# 0.10.2

- Telicent Graph Schema improvements:
    - Added `nodeFilter` argument to `inRels` and `outRels` fields to filter relationships to only those which relate
      to specific nodes in the graph
    - Improved performance of `INCLUDE` filters for `predicateFilter`, and `nodeFilter` by translating these into
      direct `dsg.stream()` calls for pre-filtering instead of post-filtering a more general `dsg.stream()` call.

# 0.10.1

- Telicent Graph Schema improvements:
    - Added `limit` and `offset` arguments to top level `nodes` and `states` queries
    - If requested `limit` exceeds maximum permitted limit then execution fails with an error
    - Added `predicateFilter` and `typeFilter` arguments to `inRels` and `outRels` field on `Node` type to allow
      filtering relationships by their predicate and/or type of the related `Node`
    - Added new `relFacets` property to `Node` type to allow summarising basic information about available relationships

# 0.10.0

- Telicent Graph Schema improvements:
    - Added new `relCounts` property to `Node` and `State` types to allow summarising available relationships
    - Added `limit` and `offset` arguments to various list fields, in combination with the new `relCounts` field this
      allows paging through the results

# 0.9.3

- Build improvements:
    - Apache Jena upgraded to 5.4.0
    - GraphQL Java upgraded to 23.1
    - Jackson upgraded to 2.19.0
    - JWT Servlet Auth upgrade to 1.0.1
    - Logback upgraded to 1.5.18
    - SLF4J upgraded to 2.0.17
    - Smart Caches Core upgraded to 0.28.2
    - Various build and test dependencies upgraded to latest available

# 0.9.2

- Build improvements:
  - Jackson upgraded to 2.18.2
  - Jena upgraded to 5.3.0
  - Logback upgraded to 1.5.16
  - Smart Caches Core upgraded to 0.27.1
  - Various build and test libraries upgraded to latest available

# 0.9.1

- Build improvements:
  - Updating Jena dependency to 5.2.0

# 0.9.0

- General improvements:
    - All `DataFetcher` implementations that interact with a `DatasetGraph` now do so inside a `Txn.calculateRead()` to
      fix an intermittent `Not in a transaction` error caused by how GraphQL Java dispatches query execution potentially
      across multiple threads
- Build improvements:
    - GraphQL Java upgraded to 22.3
    - Excluded vulnerable Protobuf dependency as isn't needed by these libraries
    - Various build and test dependencies upgraded to latest available

# 0.8.2

- Telicent Graph Schema improvements:
    - Added new `searchWithMetadata()` query with richer response schema
    - Added optional `searchType` and `typeFilter` arguments to both `search()` and `searchWithMetadata()` queries
    - Search queries have behavioural parity with `node()` and `nodes()` queries in treating any returned URI from
      search as node if it occurs in the subject/object of any triples in the data
- Build improvements:
    - Logback upgraded to 1.5.8
    - JWT Servlet Auth upgraded to 0.16.0
    - Smart Caches Core Libraries upgraded to 0.22.0
    - Various build and test dependencies upgraded to latest available

# 0.8.1

- Telicent Graph Schema now returns Nodes even if they only occur in the object position of triples in the data
- Build improvements:
    - GraphQL Java upgraded to 22.2
    - Jersey upgraded to 3.1.8
    - SLF4J upgraded to 2.0.16


# 0.8.0

- Support for validating only GraphQL endpoints as demonstration functionality in the standalone GraphQL server
- Telicent Graph Schema adds `limit` and `offset` arguments to `search` queries
- Build improvements:
    - Apache Jena upgraded to 5.1.0
    - JWT Servlet Auth upgraded to 0.15.3
    - Smart Caches Core Libraries upgraded to 0.21.2
    - Various build and test dependencies upgraded to latest available

# 0.7.0

- Upgrades to GraphQL Java 22.1

# 0.6.0

- First public release to Maven Central
- Upgrades various dependencies to most recent available releases

# 0.5.0

- Upgrades to Jena 5
- Upgrades various other dependencies to most recent releases
- The Fuseki module can now be used as a `FusekiAutoModule` if desired
- `telicent-graph-schema` improvements:
    - `period` file is now populated for `State` objects where appropriate
    - Making a `search` query now provides more informative error message when underlying Search service is unavailable

# 0.4.0

- Upgrade various dependencies to more recent usable releases

# 0.3.0

- **BREAKING** Changed namespace URI for GraphQL Fuseki Module to be telicent.io controlled

# 0.2.0

- Renamed `graphql-telicent-graph` module to `telicent-graph-schema` to make its content and intended use clearer

# 0.1.0

- First prototype release of Core APIs, example schemas, standalone server and Fuseki extension module
