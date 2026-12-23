# Neighbourhoods and paths

The generic `TraversalExecutor` and the Telicent Graph `TelicentGraphExecutor` expose three additional root fields:
`neighbourhood`, `shortestPath` and `allPaths`. The same searches are available to SPARQL as property functions
(see [SPARQL property functions](#sparql-property-functions)). Existing queries are unchanged. No additional service, LLM or ontology is needed.

## How a user would use this

In Smart Graph, selecting an entity could offer **Expand neighbourhood**, with depth and relationship filters. Selecting
two entities could offer **Find connection**. The frontend calls the corresponding GraphQL field, merges returned
resource nodes and statements into its canvas, and displays the ordered path or a partial-search message. The frontend
must use both term kind and value as node identity, and include graph identity when identifying statements.

This repository supplies the backend operations, not those UI controls. Smart Cache Graph must consume a release of
these modules; its authorised GraphQL action must pass the filtered dataset into the executor, as it does for existing
queries. Deployment-level integration tests against RDF-ABAC and distribution filtering should be run there. A later MCP
adapter can call the same operations.

## Examples

Expand one hop in either direction (the default):

```graphql
query {
  neighbourhood(node: "https://example.org/alice", depth: 1, maxNodes: 100, maxEdges: 200) {
    status
    limitReason
    nodes { kind value }
    edges {
      subject { kind value }
      predicate
      object { kind value }
      graph
      direction
    }
  }
}
```

Find one shortest outgoing path, optionally restricting predicates:

```graphql
query {
  shortestPath(
    from: "https://example.org/alice"
    to: "https://example.org/company"
    maxHops: 4
    direction: OUT
    predicates: ["https://example.org/worksFor", "https://example.org/owns"]
  ) {
    status
    limitReason
    length
    examinedEdges
    nodes { kind value }
    edges { subject { kind value } predicate object { kind value } graph direction }
  }
}
```

List every simple path (no repeated node), shortest first. `shortestOnly: true` keeps only the paths of the
shortest length, as Cypher's `allShortestPaths` does:

```graphql
query {
  allPaths(from: "https://example.org/alice", to: "https://example.org/company", maxHops: 4, maxPaths: 10) {
    status
    limitReason
    paths {
      length
      nodes { kind value }
      edges { subject { kind value } predicate object { kind value } graph direction }
    }
  }
}
```

The same fields are available on the generic `Traversal` root. Configure a Fuseki GraphQL endpoint with
`io.telicent.jena.graphql.execution.TraversalExecutor` to use that schema; Telicent Graph deployments use their existing
Telicent executor and endpoint. See [Fuseki configuration](fuseki-module.md).

## Semantics

- Breadth-first search finds one path with the fewest edges **in the supplied dataset**. All traversed statements must
  be visible. It never searches raw storage and then filters the chosen path. Equal-length ties follow store order;
  the chosen path is not guaranteed to be stable between requests.
- `OUT` follows subject to object, `IN` follows object to subject, and `BOTH` treats relationships as bidirectional.
  Path nodes are ordered from the requested start to the target. Each edge retains its RDF orientation and records
  the direction followed. Neighbourhood edge directions describe their first discovery.
- Root endpoints and predicate filters are absolute IRIs. URI and blank nodes can be intermediate vertices; literals
  and RDF triple terms are not traversal vertices. Literal properties can be retrieved through existing fields.
- Omit `graph` to traverse all visible graphs. Supply a named graph IRI to restrict traversal. Identical triples in
  different graphs remain distinct statements. An edge's null `graph` denotes the default graph; blank graph names
  use the `_:` prefix. Cross-graph paths are possible when no graph filter is supplied.
- An empty `predicates` list means all predicates. A neighbourhood returns the examined resource relationships from
  expanded nodes, not every edge of the induced subgraph at the depth boundary.
- A starting node is returned only when it occurs as subject or object of a visible statement in the selected graph
  scope. A zero-hop path succeeds only with that evidence. This does not claim the node itself has a separate ACL.
- These operations do not explain hidden data, reveal hidden alternatives, or report hidden node/edge counts.

## Outcomes and limits

| Status | Meaning |
|---|---|
| `FOUND` | A shortest path, or for `allPaths` every path within bounds, was found. `length` is the hop count; a visible endpoint to itself has length zero. |
| `NOT_FOUND` | No path exists within the specified hop, graph and predicate bounds. This does not prove global disconnection. |
| `COMPLETE` | Neighbourhood expansion completed within the requested depth and filters. |
| `LIMIT_REACHED` | A budget or cancellation stopped the search. Do not present this as proof that no path exists. |

Unsuccessful path searches return empty node and edge lists. A limited neighbourhood can contain a useful partial
result. `limitReason` is `MAX_NODES`, `MAX_EDGES`, `MAX_EXAMINED_EDGES`, `TIMEOUT`, `CANCELLED` or, for `allPaths`
only, `MAX_PATHS`. `MAX_PATHS` means more than `maxPaths` paths exist: the first `maxPaths` (shortest first) are
returned. A budget or timeout while enumerating paths returns the paths found so far, also with `LIMIT_REACHED`.

`allPaths` first searches backwards from the target to find which nodes can reach it within `maxHops`, then
enumerates paths forwards through those nodes only, so its cost follows the number of paths rather than the size of
the graph. Paths through different statements (another predicate, or the same triple in another graph) are distinct.
The number of paths can still grow exponentially with `maxHops`; keep `maxHops` small on densely connected data.
`maxNodes` and `maxEdges` bound the backward search.

| Argument | Default | Allowed range |
|---|---:|---:|
| `depth` (neighbourhood) | 1 | 0–10 |
| `maxHops` (shortestPath) | 6 | 0–10 |
| `maxHops` (allPaths) | 4 | 0–10 |
| `maxPaths` (allPaths) | 10 | 1–1000 |
| `maxNodes` | 1000 | 1–5000 |
| `maxEdges` | 2000 | 1–10000 |
| `maxExaminedEdges` | 10000 | 1–100000 |
| `timeoutMs` | 1000 | 1–5000 |

At most 100 predicate IRIs may be supplied. Invalid arguments produce GraphQL errors. `maxNodes` counts discovered
resources, including the start. `maxEdges` bounds retained discovery statements, not only the final path length.
`maxExaminedEdges` and `examinedEdges` count statements yielded by the supplied dataset during expansion, including
literal-valued statements; they do not count statements rejected internally by a security filter or the endpoint
existence probe. Memory is bounded by the discovered nodes and retained edges rather than the complete graph.

Timeouts and cancellation are cooperative: checked between storage calls. They cannot interrupt a blocked or expensive
individual dataset/filter call. Limits apply **per root field**, not to the aggregate cost of many aliases in one
GraphQL request. Production deployments must also apply their normal request-size, query-complexity, concurrency and
request-time limits. Weighted paths are not provided.

## SPARQL property functions

`PathPropertyFunctions` exposes the same searches to SPARQL, in the namespace `http://telicent.io/path#`. The Fuseki
module registers them (`SysGraphQL.init()`); other applications call `PathPropertyFunctions.register()`. They search
the query's own dataset, so in an ABAC deployment only statements the user may see are used, exactly as for the
GraphQL fields. Inputs go in the subject list and outputs in the object list; trailing inputs and outputs may be
omitted:

```sparql
PREFIX path: <http://telicent.io/path#>

# One row per node of the shortest path, from index 0 (the start) to ?len (the target)
SELECT ?i ?node ?pred ?graph WHERE {
  (<https://example.org/alice> <https://example.org/company> 4) path:shortest (?len ?i ?node ?pred ?graph ?dir)
} ORDER BY ?i

# Every simple path, numbered by ?path; path:allShortest keeps only the shortest ones
SELECT * WHERE {
  (<https://example.org/alice> <https://example.org/company> 4 10 "BOTH")
    path:all (?path ?len ?i ?node ?pred ?graph ?dir ?status ?limitReason)
}

# One row per statement in the neighbourhood
SELECT * WHERE { (<https://example.org/alice> 2 "OUT") path:neighbourhood (?s ?p ?o ?graph ?dir) }
```

| Function | Subject list (inputs) | Object list (outputs) |
|---|---|---|
| `path:shortest` | `(from to [maxHops=6 [direction="OUT" [predicate ...]]])` | `(?length ?index ?node ?predicate ?graph ?direction)` |
| `path:all`, `path:allShortest` | `(from to [maxHops=4 [maxPaths=10 [direction="OUT" [predicate ...]]]])` | `(?path ?length ?index ?node ?predicate ?graph ?direction)` |
| `path:neighbourhood` | `(node [depth=1 [direction="BOTH" [predicate ...]]])` | `(?subject ?predicate ?object ?graph ?direction)` |

The table shows the original data columns. All functions accept two additional trailing output columns,
`?status ?limitReason`, and an optional `path:graph <IRI>` pair among the trailing input filters.

- Inputs may be variables bound earlier in the query, so one query can search from many starts or to many targets.
  Endpoints are IRIs or blank nodes; any IRIs after `direction` restrict the predicates followed.
- `?predicate`, `?graph` and `?direction` describe the statement followed into a path node, so they are unbound for
  the start (index 0). `?graph` is also unbound for the default graph. `?direction` is `"OUT"` or `"IN"`.
- Outputs may be constants, which filter rows: `(?len 0 ?node)` gives one row per path, the start.
- Append `?status ?limitReason` to the complete output list of any function to receive the same outcome as
  GraphQL. Status is repeated on each result row; the reason is unbound unless a limit was reached. Partial paths
  and neighbourhood edges are retained. When there are no result rows, this mode emits one row with only status
  and reason bound, so `NOT_FOUND`, `COMPLETE` and `LIMIT_REACHED` remain distinguishable. Output constants and
  existing bindings filter status rows just as they filter data rows.
- Shorter output lists remain supported. Without a status output, no path gives no rows and **every** exhausted
  budget, including `MAX_PATHS`, raises a query error to prevent silent truncation. The functions use the largest
  budgets allowed (5000 nodes, 10000 edges, 100000 examined statements, 5 s) and stop on cancellation or timeout.
- After the direction argument, supply `path:graph <namedGraphIRI>` to restrict the search to one named graph.
  Other trailing IRIs filter predicates as before. The marker may occur only once and requires a bound IRI.
  For example, `(<urn:a> <urn:b> 4 "OUT" path:graph <urn:public> <urn:knows>) path:shortest
  (?len ?i ?node ?pred ?graph ?dir ?status ?limitReason)` follows only `urn:knows` in `urn:public`.
  Omitting this filter searches every visible graph; an enclosing `GRAPH` pattern does not restrict the search.
- RDF-ABAC's TDB2 scan engine does not take queries with property functions, so these queries run over the filtered
  view.

## Java reuse

`GraphExploration.neighbourhood(dataset, start, options)`,
`GraphExploration.shortestPath(dataset, start, target, options)` and
`GraphExploration.allPaths(dataset, start, target, options, maxPaths, shortestOnly)` operate independently of GraphQL and execute inside a
read transaction. The caller must supply the authorised dataset; the library does not authenticate users or construct
ABAC contexts. The implementation never unwraps the dataset or uses a storage shortcut.
