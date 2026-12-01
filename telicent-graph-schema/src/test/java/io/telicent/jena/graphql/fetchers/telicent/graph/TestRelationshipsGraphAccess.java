/**
 * Copyright (C) Telicent Ltd
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with
 * the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software distributed under the License is distributed on
 * an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations under the License.
 */
package io.telicent.jena.graphql.fetchers.telicent.graph;

import graphql.schema.DataFetchingEnvironment;
import io.telicent.jena.graphql.access.DefaultGraphAccess;
import io.telicent.jena.graphql.access.GraphAccess;
import io.telicent.jena.graphql.execution.telicent.graph.TelicentExecutionContext;
import io.telicent.jena.graphql.schemas.models.EdgeDirection;
import io.telicent.jena.graphql.schemas.telicent.graph.TelicentGraphSchema;
import io.telicent.jena.graphql.schemas.telicent.graph.models.FacetInfoPlaceholder;
import io.telicent.jena.graphql.schemas.telicent.graph.models.NodePlaceholder;
import io.telicent.jena.graphql.schemas.telicent.graph.models.Relationship;
import io.telicent.jena.graphql.schemas.telicent.graph.models.TelicentGraphNode;
import io.telicent.jena.graphql.schemas.telicent.graph.models.inputs.Filter;
import io.telicent.jena.graphql.schemas.telicent.graph.models.inputs.FilterMode;
import io.telicent.jena.graphql.schemas.telicent.graph.models.inputs.InboundTypeFilter;
import io.telicent.jena.graphql.schemas.telicent.graph.models.inputs.PredicateFilter;
import org.apache.jena.graph.Node;
import org.apache.jena.sparql.core.DatasetGraph;
import org.apache.jena.sparql.core.DatasetGraphFactory;
import org.apache.jena.sparql.core.DatasetGraphWrapper;
import org.apache.jena.sparql.core.Quad;
import org.apache.jena.vocabulary.RDF;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.apache.jena.graph.NodeFactory.createURI;

/**
 * How the relationship fetchers use a {@link GraphAccess} when the dataset has one
 */
public class TestRelationshipsGraphAccess extends AbstractFetcherTests {

    private static final Node GRAPH = createURI("graph");
    private static final Node SUBJECT = createURI("subject");
    private static final Node PREDICATE = createURI("predicate");
    private static final Node TYPE = createURI("type");

    /**
     * A dataset that counts how often its quads are read
     */
    private static final class RecordingDataset extends DatasetGraphWrapper {
        private final AtomicInteger reads = new AtomicInteger();

        private RecordingDataset(DatasetGraph dsg) {
            super(dsg);
        }

        @Override
        public Iterator<Quad> find(Node g, Node s, Node p, Node o) {
            this.reads.incrementAndGet();
            return super.find(g, s, p, o);
        }

        @Override
        public Stream<Quad> stream(Node g, Node s, Node p, Node o) {
            this.reads.incrementAndGet();
            return super.stream(g, s, p, o);
        }
    }

    /**
     * A graph access that answers every count with a fixed number, recording the predicates it was asked about
     */
    private static final class FixedCountAccess extends DefaultGraphAccess {
        private final List<Collection<Node>> countCalls = new ArrayList<>();

        @Override
        public long[] countRelationships(DatasetGraph dsg, List<Node> nodes, EdgeDirection direction,
                                         Collection<Node> predicates) {
            this.countCalls.add(predicates);
            long[] counts = new long[nodes.size()];
            Arrays.fill(counts, 42);
            return counts;
        }
    }

    private static RecordingDataset datasetWith(GraphAccess access) {
        DatasetGraph base = DatasetGraphFactory.create();
        for (int i = 0; i < 100; i++) {
            base.add(GRAPH, SUBJECT, PREDICATE, createURI("object" + i));
            base.add(GRAPH, createURI("subject" + i), PREDICATE, SUBJECT);
        }
        RecordingDataset dsg = new RecordingDataset(base);
        if (access != null) {
            dsg.getContext().set(GraphAccess.SYMBOL, access);
        }
        return dsg;
    }

    private static DataFetchingEnvironment countEnvironment(DatasetGraph dsg, Map<String, Object> arguments) {
        return prepareFetchingEnvironment(new TelicentExecutionContext(dsg, ""),
                                          new NodePlaceholder(new TelicentGraphNode(SUBJECT, null)), arguments);
    }

    private static Map<String, Object> filter(String argument, String mode, Node... values) {
        return Map.of(argument, Map.of(TelicentGraphSchema.ARGUMENT_MODE, mode, TelicentGraphSchema.ARGUMENT_VALUES,
                                       Stream.of(values).map(Node::getURI).toList()));
    }

    @Test
    public void givenGraphAccess_whenCountingRelationships_thenCountComesFromGraphAccessAndNoQuadsAreRead()
            throws Exception {
        // Given
        FixedCountAccess access = new FixedCountAccess();
        RecordingDataset dsg = datasetWith(access);
        AtomicInteger listsBuilt = new AtomicInteger();
        RelationshipCountsFetcher fetcher = new RelationshipCountsFetcher(EdgeDirection.IN) {
            @Override
            protected List<Quad> generateRelationships(DatasetGraph dsg, TelicentGraphNode node,
                                                       List<Filter> filters) {
                listsBuilt.incrementAndGet();
                return super.generateRelationships(dsg, node, filters);
            }
        };

        // When
        Integer count = fetcher.get(countEnvironment(dsg, Map.of()));

        // Then
        Assert.assertEquals(count, 42);
        Assert.assertEquals(listsBuilt.get(), 0);
        Assert.assertEquals(dsg.reads.get(), 0);
        Assert.assertEquals(access.countCalls, List.of(List.of()));
    }

    @Test
    public void givenGraphAccessAndPredicateIncludeFilter_whenCounting_thenPredicatesArePassedOn() throws Exception {
        // Given
        FixedCountAccess access = new FixedCountAccess();
        RecordingDataset dsg = datasetWith(access);

        // When
        Integer count = new RelationshipCountsFetcher(EdgeDirection.OUT).get(
                countEnvironment(dsg, filter(TelicentGraphSchema.ARGUMENT_PREDICATE_FILTER, "INCLUDE", PREDICATE)));

        // Then
        Assert.assertEquals(count, 42);
        Assert.assertEquals(access.countCalls.size(), 1);
        Assert.assertEquals(Set.copyOf(access.countCalls.get(0)), Set.of(PREDICATE));
        Assert.assertEquals(dsg.reads.get(), 0);
    }

    @Test
    public void givenGraphAccessAndFilterItCannotExpress_whenCounting_thenQuadsAreReadAsBefore() throws Exception {
        for (Map<String, Object> arguments : List.of(
                filter(TelicentGraphSchema.ARGUMENT_PREDICATE_FILTER, "EXCLUDE", RDF.type.asNode()),
                filter(TelicentGraphSchema.ARGUMENT_TYPE_FILTER, "INCLUDE", TYPE),
                filter(TelicentGraphSchema.ARGUMENT_NODE_FILTER, "INCLUDE", createURI("object1")))) {
            // Given
            FixedCountAccess access = new FixedCountAccess();
            RecordingDataset dsg = datasetWith(access);
            RecordingDataset without = datasetWith(null);

            // When
            Integer count = new RelationshipCountsFetcher(EdgeDirection.OUT).get(countEnvironment(dsg, arguments));
            Integer expected =
                    new RelationshipCountsFetcher(EdgeDirection.OUT).get(countEnvironment(without, arguments));

            // Then
            Assert.assertEquals(count, expected);
            Assert.assertTrue(access.countCalls.isEmpty());
            Assert.assertTrue(dsg.reads.get() > 0);
        }
    }

    @Test
    public void givenNoGraphAccess_whenCounting_thenQuadsAreRead() throws Exception {
        // Given
        RecordingDataset dsg = datasetWith(null);

        // When
        Integer count = new RelationshipCountsFetcher(EdgeDirection.OUT).get(countEnvironment(dsg, Map.of()));

        // Then
        Assert.assertEquals(count, 100);
        Assert.assertTrue(dsg.reads.get() > 0);
    }

    @Test
    public void givenNoGraphAccess_whenCounting_thenNoListIsBuiltOrHeldAndTriplesAreCountedOnce() throws Exception {
        for (EdgeDirection direction : EdgeDirection.values()) {
            // Given
            RecordingDataset dsg = datasetWith(null);
            // The same relationships again in a second graph
            Node other = createURI("graph2");
            for (int i = 0; i < 100; i++) {
                dsg.add(other, SUBJECT, PREDICATE, createURI("object" + i));
                dsg.add(other, createURI("subject" + i), PREDICATE, SUBJECT);
            }
            TelicentExecutionContext context = new TelicentExecutionContext(dsg, "");
            AtomicInteger listsBuilt = new AtomicInteger();
            RelationshipCountsFetcher counts = new RelationshipCountsFetcher(direction) {
                @Override
                protected List<Quad> generateRelationships(DatasetGraph dsg, TelicentGraphNode node,
                                                           List<Filter> filters) {
                    listsBuilt.incrementAndGet();
                    return super.generateRelationships(dsg, node, filters);
                }
            };
            RelationshipsFetcher page = new RelationshipsFetcher(direction) {
                @Override
                protected List<Quad> generateRelationships(DatasetGraph dsg, TelicentGraphNode node,
                                                           List<Filter> filters) {
                    listsBuilt.incrementAndGet();
                    return super.generateRelationships(dsg, node, filters);
                }
            };

            // When
            Integer count = counts.get(prepareFetchingEnvironment(context, new NodePlaceholder(
                    new TelicentGraphNode(SUBJECT, null)), Map.of()));
            boolean heldAfterCount = page.isSelected(pageEnvironment(context, Map.of()),
                                                     new TelicentGraphNode(SUBJECT, null));

            // Then
            Assert.assertEquals(count, 100);
            Assert.assertEquals(listsBuilt.get(), 0);
            Assert.assertFalse(heldAfterCount);
        }
    }

    @Test
    public void givenDefaultGraphAccess_whenCounting_thenSameCountsAsWithout() throws Exception {
        for (EdgeDirection direction : EdgeDirection.values()) {
            // Given
            RecordingDataset with = datasetWith(new DefaultGraphAccess());
            RecordingDataset without = datasetWith(null);

            // When
            Integer a = new RelationshipCountsFetcher(direction).get(countEnvironment(with, Map.of()));
            Integer b = new RelationshipCountsFetcher(direction).get(countEnvironment(without, Map.of()));

            // Then
            Assert.assertEquals(a, b);
            Assert.assertEquals(a, 100);
        }
    }

    /**
     * A graph access that records the pages it is asked for and answers them from the default implementation
     */
    private static final class RecordingPageAccess extends DefaultGraphAccess {
        private final List<long[]> pageCalls = new ArrayList<>();
        private final List<Collection<Node>> pagePredicates = new ArrayList<>();

        @Override
        public Stream<Quad> relationships(DatasetGraph dsg, Node node, EdgeDirection direction,
                                          Collection<Node> predicates, long offset, long limit) {
            this.pageCalls.add(new long[] { offset, limit });
            this.pagePredicates.add(predicates);
            return super.relationships(dsg, node, direction, predicates, offset, limit);
        }
    }

    private static DataFetchingEnvironment pageEnvironment(TelicentExecutionContext context,
                                                           Map<String, Object> arguments) {
        return prepareFetchingEnvironment(context, new TelicentGraphNode(SUBJECT, null), arguments);
    }

    private static List<String> objects(List<Relationship> relationships) {
        return relationships.stream().map(r -> r.getDomain().getUri() + " " + r.getRange().getUri()).toList();
    }

    @Test
    public void givenGraphAccess_whenFetchingAPage_thenOnlyThatPageIsAskedForWithAZeroBasedOffset() throws Exception {
        // Given
        RecordingPageAccess access = new RecordingPageAccess();
        RecordingDataset dsg = datasetWith(access);
        AtomicInteger listsBuilt = new AtomicInteger();
        RelationshipsFetcher fetcher = new RelationshipsFetcher(EdgeDirection.OUT) {
            @Override
            protected List<Quad> generateRelationships(DatasetGraph dsg, TelicentGraphNode node,
                                                       List<Filter> filters) {
                listsBuilt.incrementAndGet();
                return super.generateRelationships(dsg, node, filters);
            }
        };
        Map<String, Object> arguments =
                Map.of(TelicentGraphSchema.ARGUMENT_OFFSET, 3, TelicentGraphSchema.ARGUMENT_LIMIT, 5);

        // When
        List<Relationship> page = fetcher.get(pageEnvironment(new TelicentExecutionContext(dsg, ""), arguments));
        List<Relationship> expected = new RelationshipsFetcher(EdgeDirection.OUT).get(
                pageEnvironment(new TelicentExecutionContext(datasetWith(null), ""), arguments));

        // Then
        Assert.assertEquals(objects(page), objects(expected));
        Assert.assertEquals(page.size(), 5);
        Assert.assertEquals(listsBuilt.get(), 0);
        Assert.assertEquals(access.pageCalls.size(), 1);
        Assert.assertEquals(access.pageCalls.get(0), new long[] { 2, 5 });
        Assert.assertEquals(access.pagePredicates.get(0), List.of());
    }

    @Test
    public void givenGraphAccess_whenFetchingPagesWithDefaultLimitAndPredicates_thenSameAsWithout() throws Exception {
        for (EdgeDirection direction : EdgeDirection.values()) {
            for (Map<String, Object> arguments : List.of(Map.<String, Object>of(),
                                                         Map.<String, Object>of(TelicentGraphSchema.ARGUMENT_OFFSET, 90),
                                                         filter(TelicentGraphSchema.ARGUMENT_PREDICATE_FILTER,
                                                                "INCLUDE", PREDICATE))) {
                // Given
                RecordingPageAccess access = new RecordingPageAccess();

                // When
                List<Relationship> with = new RelationshipsFetcher(direction).get(
                        pageEnvironment(new TelicentExecutionContext(datasetWith(access), ""), arguments));
                List<Relationship> without = new RelationshipsFetcher(direction).get(
                        pageEnvironment(new TelicentExecutionContext(datasetWith(null), ""), arguments));

                // Then
                Assert.assertEquals(access.pageCalls.size(), 1);
                Assert.assertEquals(objects(with), objects(without));
            }
        }
    }

    private static void buildListForRequest(TelicentExecutionContext context) throws Exception {
        // Facets need the whole list, so asking for them builds it for the request
        new RelationshipPredicateFacetsFetcher(EdgeDirection.OUT).get(
                prepareFetchingEnvironment(context, new FacetInfoPlaceholder(
                        new TelicentGraphNode(SUBJECT, null), null, null), Map.of()));
    }

    @Test
    public void givenListAlreadyBuiltForTheRequest_whenCounting_thenTheListIsCounted() throws Exception {
        // Given
        FixedCountAccess countAccess = new FixedCountAccess();
        RecordingDataset dsg = datasetWith(countAccess);
        TelicentExecutionContext context = new TelicentExecutionContext(dsg, "");
        buildListForRequest(context);

        // When
        Integer count = new RelationshipCountsFetcher(EdgeDirection.OUT).get(
                prepareFetchingEnvironment(context, new NodePlaceholder(new TelicentGraphNode(SUBJECT, null)),
                                           Map.of()));

        // Then
        Assert.assertEquals(count, 100);
        Assert.assertTrue(countAccess.countCalls.isEmpty());
    }

    @Test
    public void givenListAlreadyBuiltForTheRequest_whenFetchingAPage_thenThePageStillComesFromGraphAccess()
            throws Exception {
        // Given
        RecordingPageAccess pageAccess = new RecordingPageAccess();
        RecordingDataset dsg = datasetWith(pageAccess);
        TelicentExecutionContext context = new TelicentExecutionContext(dsg, "");
        buildListForRequest(context);

        // When
        List<Relationship> page = new RelationshipsFetcher(EdgeDirection.OUT).get(pageEnvironment(context, Map.of()));

        // Then
        Assert.assertEquals(page.size(), TelicentGraphSchema.DEFAULT_LIMIT);
        Assert.assertEquals(pageAccess.pageCalls.size(), 1);
    }

    /**
     * A graph access that returns relationships in the reverse of the order the dataset streams them, as a store
     * with its own indexes is free to do
     */
    private static final class ReverseOrderAccess extends DefaultGraphAccess {
        @Override
        public Stream<Quad> relationships(DatasetGraph dsg, Node node, EdgeDirection direction,
                                          Collection<Node> predicates, long offset, long limit) {
            List<Quad> all;
            try (Stream<Quad> quads = super.relationships(dsg, node, direction, predicates, 0, Long.MAX_VALUE)) {
                all = new ArrayList<>(quads.toList());
            }
            Collections.reverse(all);
            return all.stream().skip(offset).limit(limit);
        }
    }

    @Test
    public void givenGraphAccessWithItsOwnOrder_whenPagingWithAndWithoutOtherFields_thenNoRelationshipIsRepeatedOrMissed()
            throws Exception {
        // Given
        RecordingDataset dsg = datasetWith(new ReverseOrderAccess());
        List<String> everything = objects(new RelationshipsFetcher(EdgeDirection.OUT).get(
                pageEnvironment(new TelicentExecutionContext(datasetWith(null), ""),
                                Map.of(TelicentGraphSchema.ARGUMENT_LIMIT, 100))));
        Assert.assertEquals(everything.size(), 100);

        // When
        // Pages are fetched by separate requests, and every other one also asks for facets, which builds the full
        // list of the same relationships in the dataset's own order
        List<String> paged = new ArrayList<>();
        for (int page = 0; page < 10; page++) {
            TelicentExecutionContext context = new TelicentExecutionContext(dsg, "");
            if (page % 2 == 1) {
                buildListForRequest(context);
            }
            paged.addAll(objects(new RelationshipsFetcher(EdgeDirection.OUT).get(pageEnvironment(context, Map.of(
                    TelicentGraphSchema.ARGUMENT_OFFSET, page * 10 + 1, TelicentGraphSchema.ARGUMENT_LIMIT, 10)))));
        }

        // Then
        Assert.assertEquals(paged.size(), 100);
        Assert.assertEquals(new HashSet<>(paged).size(), 100, "A relationship was repeated across pages");
        Assert.assertEquals(new HashSet<>(paged), new HashSet<>(everything));
        List<String> reversed = new ArrayList<>(everything);
        Collections.reverse(reversed);
        Assert.assertEquals(paged, reversed, "Every page should have come from the graph access, in its order");
    }

    /**
     * A dataset wrapper that hides some relationships from its callers, as a security labels filter does
     */
    private static final class HidingDataset extends DatasetGraphWrapper {
        private HidingDataset(DatasetGraph dsg) {
            super(dsg);
        }

        private static boolean visible(Quad quad) {
            // Hide every relationship to or from a node whose name ends in 7
            return !quad.getObject().getURI().endsWith("7") && !quad.getSubject().getURI().endsWith("7");
        }

        @Override
        public Iterator<Quad> find(Node g, Node s, Node p, Node o) {
            return stream(g, s, p, o).iterator();
        }

        @Override
        public Stream<Quad> stream(Node g, Node s, Node p, Node o) {
            return super.stream(g, s, p, o).filter(HidingDataset::visible);
        }
    }

    /**
     * A graph access that answers from its own store whatever dataset it is handed, i.e. one that would bypass a
     * filtering wrapper if it were used through it, but which correctly says it supports only its own store
     */
    private static final class OwnStoreAccess extends DefaultGraphAccess {
        private final DatasetGraph store;
        private final AtomicInteger calls = new AtomicInteger();

        private OwnStoreAccess(DatasetGraph store) {
            this.store = store;
        }

        @Override
        public boolean supports(DatasetGraph dsg) {
            return dsg == this.store;
        }

        @Override
        public long[] countRelationships(DatasetGraph dsg, List<Node> nodes, EdgeDirection direction,
                                         Collection<Node> predicates) {
            this.calls.incrementAndGet();
            return super.countRelationships(this.store, nodes, direction, predicates);
        }

        @Override
        public Stream<Quad> relationships(DatasetGraph dsg, Node node, EdgeDirection direction,
                                          Collection<Node> predicates, long offset, long limit) {
            this.calls.incrementAndGet();
            return super.relationships(this.store, node, direction, predicates, offset, limit);
        }
    }

    @Test
    public void givenFilteringWrapperOverAStoreWithGraphAccess_whenCountingAndPaging_thenHiddenRelationshipsStayHidden()
            throws Exception {
        // Given
        DatasetGraph store = datasetWith(null).getWrapped();
        OwnStoreAccess access = new OwnStoreAccess(store);
        store.getContext().set(GraphAccess.SYMBOL, access);
        DatasetGraph filtered = new HidingDataset(store);
        // The wrapper shares the store's context, so the store's graph access is visible through it
        Assert.assertSame(filtered.getContext().get(GraphAccess.SYMBOL), access);
        Map<String, Object> wholeList = Map.of(TelicentGraphSchema.ARGUMENT_LIMIT, 100);

        for (EdgeDirection direction : EdgeDirection.values()) {
            // When
            Integer count = new RelationshipCountsFetcher(direction).get(
                    countEnvironment(filtered, Map.of()));
            List<Relationship> page = new RelationshipsFetcher(direction).get(
                    pageEnvironment(new TelicentExecutionContext(filtered, ""), wholeList));

            // Then
            // 10 of the 100 relationships in each direction involve a node whose name ends in 7
            Assert.assertEquals(count, 90);
            Assert.assertEquals(page.size(), 90);
            Assert.assertTrue(objects(page).stream().noneMatch(o -> o.endsWith("7") || o.contains("7 ")),
                              "A hidden relationship was returned");
        }
        Assert.assertEquals(access.calls.get(), 0, "The store's graph access must not be used through the filter");

        // And used directly on the store, for which it says it is supported, it is used and nothing is hidden
        Assert.assertEquals(new RelationshipCountsFetcher(EdgeDirection.OUT).get(countEnvironment(store, Map.of())),
                            100);
        Assert.assertEquals(access.calls.get(), 1);
    }

    /**
     * A graph access whose page stream records whether it was closed
     */
    private static final class ClosingAccess extends DefaultGraphAccess {
        private final AtomicInteger opened = new AtomicInteger();
        private final AtomicInteger closed = new AtomicInteger();

        @Override
        public Stream<Quad> relationships(DatasetGraph dsg, Node node, EdgeDirection direction,
                                          Collection<Node> predicates, long offset, long limit) {
            this.opened.incrementAndGet();
            return super.relationships(dsg, node, direction, predicates, offset, limit)
                        .onClose(this.closed::incrementAndGet);
        }
    }

    @Test
    public void givenGraphAccess_whenFetchingAPage_thenItsStreamIsClosed() throws Exception {
        // Given
        ClosingAccess access = new ClosingAccess();
        RecordingDataset dsg = datasetWith(access);

        // When
        List<Relationship> page = new RelationshipsFetcher(EdgeDirection.OUT).get(
                pageEnvironment(new TelicentExecutionContext(dsg, ""), Map.of()));

        // Then
        Assert.assertEquals(page.size(), TelicentGraphSchema.DEFAULT_LIMIT);
        Assert.assertEquals(access.opened.get(), 1);
        Assert.assertEquals(access.closed.get(), 1);
    }

    @Test
    public void givenFilters_whenTranslatingToGraphAccessPredicates_thenOnlyPredicateIncludesAreExpressible() {
        Node a = createURI("a");
        Node b = createURI("b");
        Node c = createURI("c");

        Assert.assertEquals(AbstractRelationshipsFetcher.graphAccessPredicates(List.of()), Optional.of(List.of()));
        Optional<Set<Node>> included = AbstractRelationshipsFetcher.graphAccessPredicates(
                List.of(new PredicateFilter(FilterMode.INCLUDE, List.of(a, b)))).map(Set::copyOf);
        Assert.assertEquals(included, Optional.of(Set.of(a, b)));
        Assert.assertEquals(AbstractRelationshipsFetcher.graphAccessPredicates(
                                    List.of(new PredicateFilter(FilterMode.INCLUDE, List.of(a, b)),
                                            new PredicateFilter(FilterMode.INCLUDE, List.of(b, c))))
                                                        .map(Set::copyOf), Optional.of(Set.of(b)));
        Assert.assertEquals(AbstractRelationshipsFetcher.graphAccessPredicates(
                List.of(new PredicateFilter(FilterMode.INCLUDE, List.of(a)),
                        new PredicateFilter(FilterMode.INCLUDE, List.of(c)))), Optional.empty());
        Assert.assertEquals(AbstractRelationshipsFetcher.graphAccessPredicates(
                List.of(new PredicateFilter(FilterMode.EXCLUDE, List.of(a)))), Optional.empty());
        Assert.assertEquals(AbstractRelationshipsFetcher.graphAccessPredicates(
                List.of(new InboundTypeFilter(FilterMode.INCLUDE, List.of(a)))), Optional.empty());
    }
}
