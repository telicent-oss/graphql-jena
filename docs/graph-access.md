# Graph Access

`GraphAccess`, in the `io.telicent.jena.graphql.access` package of `graphql-jena-core`, is an optional interface
through which a store can answer common graph questions in its own engine, rather than having fetchers stream every
relevant quad through Jena's `DatasetGraph` API.

It is store-neutral: it depends only on Jena, its questions are plain graph questions, and it knows nothing about any
GraphQL schema or ontology.  It is entirely optional: a dataset that does not provide one, which includes TDB2 and
Jena's in-memory datasets, is served exactly as it would be without the interface.

## Questions

The interface asks these questions.  Further questions may be added in future versions.

| Method | Question |
|---|---|
| `countRelationships(dsg, nodes, direction, predicates)` | For each node, how many relationships go from it (`OUT`) or to it (`IN`) |
| `relationships(dsg, node, direction, predicates, offset, limit)` | One page of those relationships |
| `follow(dsg, starts, path)` | For each start node, the distinct ends reached by following a fixed path |
| `countFollow(dsg, starts, path)` | For each start node, how many ends `follow` gives |

A *relationship* of a node is a distinct `(subject, predicate, object)` triple, in any graph of the dataset (default or
named), counted once however many graphs contain it, whose subject (`OUT`) or object (`IN`) is the node and whose other
end is a URI or a blank node.  `predicates` restricts the relationships to those predicates, `null` or empty means any
predicate.

## Paths

A `Path` is a short trunk of `Step`s, optionally ending in two or more branches read from every node the trunk
reaches.  A step goes across one triple whose predicate is one of its predicates (any predicate if it has none), `OUT`
from subject to object or `IN` from object to subject, and keeps the other end if it is of the step's `EndKind`
(`ANY`, `NODE` for a URI or blank node, `LITERAL`).  For each start, `follow` returns the distinct ends of the last
step, as `End`s; the nodes in the middle of the path are not returned, so a store can answer without decoding them.

- `Path.withPredicates()`: each end carries the predicate of the triple that reached it.
- `Path.excludingStart()`: an end that is its own start is left out.
- `Path.page(offset, limit)`: one page of each start's ends (0-based offset; not with branches).
- `Path.branches(...)`: every end of a start carries a `group`, shared by the ends read from the same trunk node, and a
  `branch`, so a value and a unit read from the same node can be paired.

`follow` and `countFollow` are default methods that answer hop by hop through `DatasetGraph.stream()`, so an existing
implementation needs no change; a store overrides them to answer in its own engine.  The fetcher that uses a path
supplies its predicates, so nothing in the interface names a schema or an ontology.

### Examples

These shortcut paths of the IES ontology are the kind a schema field can hide behind one field.  They are examples:
nothing in this library defines such fields.

```java
// A name: entity -> ies:isRepresentedAs -> representation -> ies:representationValue -> literal
Path name = Path.of(Step.out(IES_IS_REPRESENTED_AS), Step.out(IES_REPRESENTATION_VALUE).to(EndKind.LITERAL));

// The attributes of an entity's states: entity <- ies:isStateOf <- state -> any predicate -> node
Path stateAttributes = Path.of(Step.in(IES_IS_STATE_OF), Step.out().to(EndKind.NODE)).withPredicates();

// Co-participants in the same events, the entity itself left out
Path coParticipants = Path.of(Step.in(IES_IS_PARTICIPATION_OF), Step.out(IES_IS_PARTICIPANT_IN),
                              Step.in(IES_IS_PARTICIPANT_IN), Step.out(IES_IS_PARTICIPATION_OF)).excludingStart();

// Measures: each characteristic's value and unit, paired by group
Path measures = Path.of(Step.out(IES_HAS_CHARACTERISTIC))
                    .branches(List.of(Step.out(IES_HAS_VALUE), Step.out(IES_REPRESENTATION_VALUE).to(EndKind.LITERAL)),
                              List.of(Step.out(IES_MEASURE_UNIT)));

List<List<End>> names = access.follow(dsg, entities, name);   // one call for every entity
```

`TestPathExamples` runs each of these on a small IES-shaped dataset.

## Contract

- Answers must equal those of `DefaultGraphAccess`, which streams quads from the dataset via
  `DatasetGraph.stream()` and de-duplicates them by triple.
- An implementation is only used for a dataset it says it supports.  `GraphAccess.get(dsg)` asks
  `supports(dsg)` about the exact dataset the fetcher holds and returns `null` unless the answer is `true`, in which
  case the fetcher streams quads through that dataset as it always has.  See [Access control](#access-control).
- Methods are called with the dataset the fetcher was given, inside the caller's transaction, and must answer as that
  dataset would, so that any access control or graph visibility the dataset applies to `stream()` applies to the
  answers too.
- `countRelationships` returns one count per node, in the order of `nodes`.
- `relationships` returns each distinct triple once, as a `Quad` whose graph carries no meaning, in an order that is
  stable for the same arguments while the dataset is unchanged.  That order need not be the order in which the
  dataset streams its quads.  `offset` is 0-based, i.e. an offset of `0` starts from the first relationship, and
  negative values of `offset` or `limit` are rejected.  The caller closes the returned stream.
- `countNodeRelationships` is the single node form of `countRelationships`.  By default it calls the list form, so an
  implementation need not provide it.

- `follow` returns one list per start, in the order of `starts`: the distinct ends, an end reached by several routes or
  through the same triple in several graphs given once (with predicates, once per predicate), in an order that is
  stable for the same arguments while the dataset is unchanged.  `countFollow` returns, for start `i` and branch `b`,
  the count at `i * path.outputs() + b`.

The contract tests are in the `graphql-jena-core` test JAR as `AbstractGraphAccessTests`.  A store with its own
implementation can extend that class, supplying its own dataset, to show that it gives the same answers.

## Providing an Implementation

A store places its implementation in the dataset's context:

```java
dsg.getContext().set(GraphAccess.SYMBOL, new MyStoreGraphAccess());
```

and implements `supports(DatasetGraph)`, for which there is deliberately no default.

## Access control

Jena's dataset wrappers usually share the context of the dataset they wrap.  So when a store's dataset is wrapped,
e.g. by a layer that hides the quads a user's security labels do not permit them to see, the store's `GraphAccess` is
visible in the wrapper's context too.  A store that then answered from its own storage would return, or count,
relationships the wrapper exists to hide.

`supports(DatasetGraph)` is the safeguard, and the safe behaviour is the default:

- `GraphAccess.get(dsg)` only returns an implementation that has said it supports that exact dataset object.
  Otherwise it returns `null`, and the fetcher reads through the dataset, wrappers and all, exactly as it does when
  there is no `GraphAccess`.
- An implementation must return `true` only when its answers for that dataset honour everything the dataset applies
  to `stream()`.  For a wrapper around its own dataset that means recognising every layer of wrapping, and either
  knowing that the layer passes quads through unchanged or applying the same filtering itself.
- An implementation must return `false` for any dataset or wrapper it does not recognise.  The simplest correct
  implementation is `return dsg == myDataset;`.
- `DefaultGraphAccess` supports every dataset, as it only ever reads through the dataset it is given.

`TestRelationshipsGraphAccess` has a test with a filtering wrapper over a store whose `GraphAccess` reads the store
directly: counts and pages through the wrapper exclude the hidden relationships, and the store's `GraphAccess` is not
called.

## Using it from a Fetcher

`GraphAccess.get(dsg)` returns the dataset's implementation, or `null` if it has none, in which case a fetcher uses the
`DatasetGraph` API as it always has.  For example, a fetcher that counts the outgoing relationships of a node:

```java
public class OutgoingCountFetcher implements DataFetcher<Long> {

    @Override
    public Long get(DataFetchingEnvironment environment) {
        DatasetGraph dsg = environment.getLocalContext();
        Node node = NodeFactory.createURI(environment.getArgument("uri"));
        return Txn.calculateRead(dsg, () -> {
            GraphAccess access = GraphAccess.get(dsg);
            if (access != null) {
                // Counted by the store, without reading the relationships into Java
                return access.countNodeRelationships(dsg, node, EdgeDirection.OUT, null);
            }
            // No GraphAccess: stream and de-duplicate as before
            try (Stream<Quad> quads = dsg.stream(Node.ANY, node, Node.ANY, Node.ANY)) {
                return quads.filter(q -> q.getObject().isURI() || q.getObject().isBlank())
                            .map(Quad::asTriple)
                            .distinct()
                            .count();
            }
        });
    }
}
```

## Batching

`GraphAccessLoaders` is a graphql-java `DataLoaderRegistry` over a dataset's `GraphAccess`, made for one request.  A
fetcher finds it with `GraphAccessLoaders.of(environment)` and loads one node's answer; every node loaded with the same
question while a level of the query is fetched is answered by one call.  An executor supplies it by overriding
`AbstractDatasetExecutor.createDataLoaderRegistry(dsg)` with `GraphAccessLoaders.forDataset(dsg)`, which gives `null`
for a dataset with no `GraphAccess`, so such a dataset runs exactly as before.  The batch functions complete at once,
so they run on the calling thread, inside the request's read transaction.

Batching can be turned off by setting the `GRAPH_ACCESS_BATCHING` environment variable/system property to `false`;
fields are then fetched one node at a time, through `GraphAccess` where a fetcher uses it.

## Use in the Telicent Graph Schema

- `RelationshipCountsFetcher` (`relCounts`) asks `countRelationships` for the count.
- `RelationshipsFetcher` (`inRels`, `outRels`) asks `relationships` for just the requested page, converting the
  schema's 1-based `offset` argument to the interface's 0-based offset.

- `types`, `properties` and `instances` of a `Node`, and the `types`, `properties`, `instances`, `inRels` and
  `outRels` of `relCounts`, are fetched for every node of a level in one call through `GraphAccessLoaders`, as
  one-step paths (`instances` paged in the store).  `TelicentGraphExecutor` supplies the loaders, and these fetchers are
  wrapped in a `BatchingFetcher`, which falls back to the fetcher's own `get()` when the request has none.

The relationship fetchers use `GraphAccess` only when the request's filters can be expressed as a `GraphAccess` call, i.e. there is no filter or only
predicate `INCLUDE` filters, which become the `predicates` argument.  Requests with type filters, node filters or
predicate `EXCLUDE` filters are served as before.

When another field of the same request, such as the relationship facets, has already built the full list of the same
relationships, the count is taken from that list.  A page is not: where a page comes from depends only on the dataset
and the request's filters, never on what else the request asked for, because a `GraphAccess` may order relationships
differently from the dataset, and pages of the same relationships taken from two differently ordered sources could
repeat or miss relationships.

Counts are returned through the schema's `Int` fields, which are 32-bit.  A count that does not fit, i.e. more than
2,147,483,647 relationships of one node, fails the field with an error rather than returning a wrong number.

The module's tests run twice, once without a `GraphAccess` and once with a `DefaultGraphAccess` in every test dataset,
to show that the fetchers give the same answers either way.
