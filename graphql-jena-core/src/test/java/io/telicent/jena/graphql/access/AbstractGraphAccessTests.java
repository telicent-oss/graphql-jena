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
package io.telicent.jena.graphql.access;

import io.telicent.jena.graphql.schemas.models.EdgeDirection;
import org.apache.jena.datatypes.xsd.XSDDatatype;
import org.apache.jena.graph.Node;
import org.apache.jena.graph.NodeFactory;
import org.apache.jena.graph.Triple;
import org.apache.jena.sparql.core.DatasetGraph;
import org.apache.jena.sparql.core.Quad;
import org.apache.jena.system.Txn;
import org.testng.Assert;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import java.util.*;
import java.util.function.Supplier;

/**
 * The contract of {@link GraphAccess}, for any implementation
 * <p>
 * A store that provides its own implementation can extend this class, supplying a dataset of its own holding the given
 * quads, to show that its implementation gives the same answers as {@link DefaultGraphAccess}.
 * </p>
 */
public abstract class AbstractGraphAccessTests {

    /**
     * Namespace for test terms
     */
    protected static final String EX = "https://example.org/";

    /**
     * The hub node that the test data is centred on
     */
    protected static final Node HUB = uri("hub");
    private static final Node OTHER = uri("other");
    private static final Node SINGLE = uri("single");
    private static final Node ABSENT = uri("absent");
    private static final Node BLANK = NodeFactory.createBlankNode("b1");
    private static final Node KNOWS = uri("knows");
    private static final Node LIKES = uri("likes");
    private static final Node NAME = uri("name");
    private static final Node G1 = uri("g1");
    private static final Node G2 = uri("g2");

    /**
     * Creates a URI node in the test namespace
     *
     * @param local Local name
     * @return URI node
     */
    protected static Node uri(String local) {
        return NodeFactory.createURI(EX + local);
    }

    /**
     * Creates a dataset holding exactly the given quads
     *
     * @param quads Quads
     * @return Dataset graph
     */
    protected abstract DatasetGraph createDataset(Collection<Quad> quads);

    /**
     * Gets the graph access implementation under test for the given dataset
     *
     * @param dsg Dataset graph created by {@link #createDataset(Collection)}
     * @return Graph access
     */
    protected abstract GraphAccess createAccess(DatasetGraph dsg);

    /**
     * The test data: relationships of the hub repeated across the default graph and named graphs, literals, blank
     * nodes, and a few other nodes
     *
     * @return Quads
     */
    protected static List<Quad> testQuads() {
        List<Quad> quads = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            Node n = uri("n" + i);
            Node p = i % 2 == 0 ? KNOWS : LIKES;
            // Outbound from the hub, and inbound to it, in the default graph
            quads.add(Quad.create(Quad.defaultGraphIRI, HUB, p, n));
            quads.add(Quad.create(Quad.defaultGraphIRI, n, p, HUB));
            // Some of the same triples again in named graphs
            if (i % 3 == 0) {
                quads.add(Quad.create(G1, HUB, p, n));
                quads.add(Quad.create(G2, n, p, HUB));
            }
            if (i % 5 == 0) {
                quads.add(Quad.create(G2, HUB, p, n));
                quads.add(Quad.create(G1, n, p, HUB));
            }
        }
        // Literals are not relationships
        quads.add(Quad.create(Quad.defaultGraphIRI, HUB, NAME, NodeFactory.createLiteralString("Hub")));
        quads.add(Quad.create(G1, HUB, NAME, NodeFactory.createLiteralString("A rather longer name for the hub")));
        quads.add(Quad.create(G1, HUB, KNOWS, NodeFactory.createLiteralDT("12", XSDDatatype.XSDinteger)));
        // Blank nodes are relationships
        quads.add(Quad.create(Quad.defaultGraphIRI, HUB, LIKES, BLANK));
        quads.add(Quad.create(G2, BLANK, KNOWS, HUB));
        // Other nodes
        quads.add(Quad.create(G1, OTHER, KNOWS, SINGLE));
        quads.add(Quad.create(G2, OTHER, KNOWS, SINGLE));
        return quads;
    }

    /**
     * The expected relationships, computed directly from the quads
     */
    private static Set<Triple> expected(List<Quad> quads, Node node, EdgeDirection direction,
                                        Collection<Node> predicates) {
        Set<Triple> triples = new HashSet<>();
        for (Quad q : quads) {
            Node self = direction == EdgeDirection.OUT ? q.getSubject() : q.getObject();
            Node other = direction == EdgeDirection.OUT ? q.getObject() : q.getSubject();
            if (self.equals(node) && (other.isURI() || other.isBlank()) && (predicates == null || predicates.isEmpty()
                                                                             || predicates.contains(
                    q.getPredicate()))) {
                triples.add(q.asTriple());
            }
        }
        return triples;
    }

    private <T> T read(DatasetGraph dsg, Supplier<T> action) {
        return Txn.calculateRead(dsg, action::get);
    }

    @DataProvider(name = "questions")
    public Object[][] questions() {
        List<Object[]> out = new ArrayList<>();
        List<Collection<Node>> predicateSets = new ArrayList<>();
        predicateSets.add(null);
        predicateSets.add(List.of());
        predicateSets.add(List.of(KNOWS));
        predicateSets.add(List.of(KNOWS, LIKES));
        predicateSets.add(List.of(NAME));
        predicateSets.add(List.of(ABSENT));
        for (Node node : List.of(HUB, OTHER, SINGLE, BLANK, ABSENT)) {
            for (EdgeDirection direction : EdgeDirection.values()) {
                for (Collection<Node> predicates : predicateSets) {
                    out.add(new Object[] { node, direction, predicates });
                }
            }
        }
        return out.toArray(new Object[0][]);
    }

    @Test(dataProvider = "questions")
    public void givenNode_whenCountingRelationships_thenDistinctTriplesAcrossGraphsAreCounted(Node node,
                                                                                               EdgeDirection direction,
                                                                                               Collection<Node> predicates) {
        // Given
        List<Quad> quads = testQuads();
        DatasetGraph dsg = createDataset(quads);
        GraphAccess access = createAccess(dsg);

        // When
        long[] counts = read(dsg, () -> access.countRelationships(dsg, List.of(node), direction, predicates));

        // Then
        Assert.assertEquals(counts.length, 1);
        Assert.assertEquals(counts[0], expected(quads, node, direction, predicates).size());
    }

    @Test(dataProvider = "questions")
    public void givenNode_whenListingRelationships_thenEachDistinctTripleIsReturnedOnce(Node node,
                                                                                         EdgeDirection direction,
                                                                                         Collection<Node> predicates) {
        // Given
        List<Quad> quads = testQuads();
        DatasetGraph dsg = createDataset(quads);
        GraphAccess access = createAccess(dsg);

        // When
        List<Triple> all = read(dsg, () -> access.relationships(dsg, node, direction, predicates, 0, Long.MAX_VALUE)
                                                 .map(Quad::asTriple)
                                                 .toList());

        // Then
        Assert.assertEquals(new HashSet<>(all), expected(quads, node, direction, predicates));
        Assert.assertEquals(all.size(), new HashSet<>(all).size());
    }

    @Test(dataProvider = "questions")
    public void givenNode_whenPaging_thenPagesAreStableAndMakeUpTheWholeList(Node node, EdgeDirection direction,
                                                                            Collection<Node> predicates) {
        // Given
        DatasetGraph dsg = createDataset(testQuads());
        GraphAccess access = createAccess(dsg);
        List<Triple> all = read(dsg, () -> access.relationships(dsg, node, direction, predicates, 0, Long.MAX_VALUE)
                                                 .map(Quad::asTriple)
                                                 .toList());

        for (int limit : new int[] { 1, 3, 7 }) {
            // When
            List<Triple> paged = new ArrayList<>();
            for (int offset = 0; offset <= all.size(); offset += limit) {
                long from = offset;
                paged.addAll(read(dsg, () -> access.relationships(dsg, node, direction, predicates, from, limit)
                                                   .map(Quad::asTriple)
                                                   .toList()));
            }

            // Then
            Assert.assertEquals(paged, all);
        }
        Assert.assertEquals(read(dsg, () -> access.relationships(dsg, node, direction, predicates, 0, Long.MAX_VALUE)
                                                  .map(Quad::asTriple)
                                                  .toList()), all);
    }

    @Test
    public void givenManyNodes_whenCountingRelationships_thenCountsAreInNodeOrderAndEqualListSizes() {
        // Given
        List<Quad> quads = testQuads();
        DatasetGraph dsg = createDataset(quads);
        GraphAccess access = createAccess(dsg);
        List<Node> nodes = new ArrayList<>(List.of(HUB, ABSENT, OTHER, SINGLE, BLANK, HUB));
        for (int i = 0; i < 25; i++) {
            nodes.add(uri("n" + i));
        }

        for (EdgeDirection direction : EdgeDirection.values()) {
            // When
            long[] counts = read(dsg, () -> access.countRelationships(dsg, nodes, direction, null));

            // Then
            Assert.assertEquals(counts.length, nodes.size());
            for (int i = 0; i < nodes.size(); i++) {
                Node node = nodes.get(i);
                long listed = read(dsg, () -> access.relationships(dsg, node, direction, null, 0, Long.MAX_VALUE)
                                                    .count());
                Assert.assertEquals(counts[i], listed);
                Assert.assertEquals(counts[i], expected(quads, node, direction, null).size());
            }
        }
    }

    @Test
    public void givenNoNodes_whenCountingRelationships_thenNoCounts() {
        // Given
        DatasetGraph dsg = createDataset(testQuads());
        GraphAccess access = createAccess(dsg);

        // When
        long[] counts = read(dsg, () -> access.countRelationships(dsg, List.of(), EdgeDirection.OUT, null));

        // Then
        Assert.assertEquals(counts.length, 0);
    }

    @Test
    public void givenPastTheEnd_whenPaging_thenEmpty() {
        // Given
        DatasetGraph dsg = createDataset(testQuads());
        GraphAccess access = createAccess(dsg);

        // When
        long beyond = read(dsg, () -> access.relationships(dsg, HUB, EdgeDirection.OUT, null, 1_000, 10).count());
        long none = read(dsg, () -> access.relationships(dsg, HUB, EdgeDirection.OUT, null, 0, 0).count());

        // Then
        Assert.assertEquals(beyond, 0);
        Assert.assertEquals(none, 0);
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void givenNegativeOffset_whenPaging_thenRejected() {
        // Given
        DatasetGraph dsg = createDataset(testQuads());
        GraphAccess access = createAccess(dsg);

        // When and Then
        read(dsg, () -> access.relationships(dsg, HUB, EdgeDirection.OUT, null, -1, 10).count());
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void givenNegativeLimit_whenPaging_thenRejected() {
        // Given
        DatasetGraph dsg = createDataset(testQuads());
        GraphAccess access = createAccess(dsg);

        // When and Then
        read(dsg, () -> access.relationships(dsg, HUB, EdgeDirection.OUT, null, 0, -1).count());
    }

    // ------------------------------------------------------------------ follow

    /**
     * Random quads over few terms, so triples repeat across graphs and paths run several hops: URIs, blank nodes and
     * literals as objects, the odd literal as a subject
     *
     * @param seed Seed
     * @return Quads
     */
    protected static List<Quad> pathQuads(long seed) {
        Random r = new Random(seed);
        Node[] graphs = { Quad.defaultGraphIRI, G1, G2 };
        Node[] predicates = { KNOWS, LIKES, NAME };
        List<Quad> quads = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            Node s = pathTerm(r.nextInt(12));
            if (s.isLiteral() && r.nextInt(10) != 0) {
                s = pathTerm(4 * r.nextInt(3));
            }
            quads.add(Quad.create(graphs[r.nextInt(3)], s, predicates[r.nextInt(3)], pathTerm(r.nextInt(12))));
        }
        return quads;
    }

    private static Node pathTerm(int i) {
        return switch (i % 4) {
            case 0 -> uri("t" + i);
            case 1 -> NodeFactory.createBlankNode("t" + i);
            case 2 -> NodeFactory.createLiteralString("t" + i);
            default -> NodeFactory.createLiteralDT(Integer.toString(i), org.apache.jena.datatypes.xsd.XSDDatatype.XSDinteger);
        };
    }

    private static List<Node> pathStarts() {
        List<Node> starts = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            starts.add(pathTerm(i));
        }
        starts.add(ABSENT);
        starts.add(pathTerm(4));
        return starts;
    }

    private record Hit(int branch, Node predicate, Node node) {
    }

    private record Link(Node predicate, Node end) {
    }

    private static Set<Link> oracleChain(Set<Triple> triples, List<Step> steps, Node start) {
        Set<Node> nodes = Set.of(start);
        Set<Link> links = Set.of();
        for (Step step : steps) {
            links = new HashSet<>();
            for (Triple t : triples) {
                boolean out = step.direction() == EdgeDirection.OUT;
                Node from = out ? t.getSubject() : t.getObject();
                Node to = out ? t.getObject() : t.getSubject();
                boolean kind = switch (step.kind()) {
                    case ANY -> true;
                    case NODE -> to.isURI() || to.isBlank();
                    case LITERAL -> to.isLiteral();
                };
                if (nodes.contains(from) && kind && (step.predicates().isEmpty() || step.predicates()
                                                                                            .contains(t.getPredicate()))) {
                    links.add(new Link(t.getPredicate(), to));
                }
            }
            nodes = new HashSet<>();
            for (Link l : links) {
                nodes.add(l.end());
            }
        }
        return links;
    }

    /**
     * The expected ends of one start, computed from the triples: one set of hits per trunk end (one set without
     * branches), empty sets left out, since group numbers are an implementation's own
     */
    private static Set<Set<Hit>> oracle(Set<Triple> triples, Node start, Path path) {
        Set<Set<Hit>> groups = new HashSet<>();
        List<Node> trunkEnds = new ArrayList<>();
        if (path.branches().isEmpty()) {
            trunkEnds.add(null);
        } else if (path.steps().isEmpty()) {
            trunkEnds.add(start);
        } else {
            oracleChain(triples, path.steps(), start).forEach(l -> trunkEnds.add(l.end()));
        }
        for (Node trunkEnd : new LinkedHashSet<>(trunkEnds)) {
            Set<Hit> hits = new HashSet<>();
            List<List<Step>> chains = path.branches().isEmpty() ? List.of(path.steps()) : path.branches();
            for (int b = 0; b < chains.size(); b++) {
                for (Link l : oracleChain(triples, chains.get(b), trunkEnd == null ? start : trunkEnd)) {
                    if (!(path.excludeStart() && l.end().equals(start))) {
                        hits.add(new Hit(b, path.withPredicate() ? l.predicate() : null, l.end()));
                    }
                }
            }
            if (!hits.isEmpty()) {
                groups.add(hits);
            }
        }
        return groups;
    }

    private static Set<Set<Hit>> grouped(List<End> ends) {
        Map<Integer, Set<Hit>> byGroup = new HashMap<>();
        for (End e : ends) {
            byGroup.computeIfAbsent(e.group(), g -> new HashSet<>()).add(new Hit(e.branch(), e.predicate(), e.node()));
        }
        return new HashSet<>(byGroup.values());
    }

    private static Step randomStep(Random r) {
        List<Node> predicates = switch (r.nextInt(4)) {
            case 0 -> List.of();
            case 1, 2 -> List.of(List.of(KNOWS, LIKES, NAME).get(r.nextInt(3)));
            default -> List.of(KNOWS, NAME, ABSENT);
        };
        return new Step(predicates, r.nextInt(3) == 0 ? EdgeDirection.IN : EdgeDirection.OUT,
                        EndKind.values()[r.nextInt(3)]);
    }

    private static Path randomPath(Random r) {
        boolean branched = r.nextInt(4) == 0;
        int trunk = branched ? r.nextInt(3) : 1 + r.nextInt(3);
        List<Step> steps = new ArrayList<>();
        for (int i = 0; i < trunk; i++) {
            steps.add(randomStep(r));
        }
        List<List<Step>> branches = new ArrayList<>();
        if (branched) {
            for (int b = 0; b < 2 + r.nextInt(2); b++) {
                List<Step> chain = new ArrayList<>();
                for (int i = 0; i < 1 + r.nextInt(2); i++) {
                    chain.add(randomStep(r));
                }
                branches.add(chain);
            }
        }
        return new Path(steps, branches, r.nextInt(3) == 0, r.nextBoolean(), 0, 0);
    }

    @Test
    public void givenRandomPaths_whenFollowing_thenEndsAreThoseReachedHopByHop() {
        // Given
        List<Quad> quads = pathQuads(17);
        Set<Triple> triples = new HashSet<>();
        quads.forEach(q -> triples.add(q.asTriple()));
        DatasetGraph dsg = createDataset(quads);
        GraphAccess access = createAccess(dsg);
        List<Node> starts = pathStarts();
        Random r = new Random(23);
        int reached = 0;

        for (int k = 0; k < 150; k++) {
            Path path = randomPath(r);

            // When
            List<List<End>> ends = read(dsg, () -> access.follow(dsg, starts, path));
            long[] counts = read(dsg, () -> access.countFollow(dsg, starts, path));

            // Then
            Assert.assertEquals(ends.size(), starts.size());
            Assert.assertEquals(counts.length, starts.size() * path.outputs());
            for (int i = 0; i < starts.size(); i++) {
                List<End> have = ends.get(i);
                Assert.assertEquals(grouped(have), oracle(triples, starts.get(i), path), "start " + i + ", " + path);
                Assert.assertEquals(new HashSet<>(have).size(), have.size(), "each end once, " + path);
                for (int b = 0; b < path.outputs(); b++) {
                    int branch = b;
                    Assert.assertEquals(counts[i * path.outputs() + b],
                                        have.stream().filter(e -> e.branch() == branch).count(),
                                        "count, start " + i + " branch " + b + ", " + path);
                }
                if (!have.isEmpty()) {
                    reached++;
                }
            }
        }
        Assert.assertTrue(reached > 150, "the random paths reach something: " + reached);
    }

    @Test
    public void givenPagedPaths_whenFollowing_thenPagesAreStableSlicesOfTheWholeList() {
        // Given
        DatasetGraph dsg = createDataset(pathQuads(29));
        GraphAccess access = createAccess(dsg);
        List<Node> starts = pathStarts();
        Random r = new Random(31);

        for (int k = 0; k < 60; k++) {
            Path whole = randomPath(r);
            if (!whole.branches().isEmpty()) {
                continue;
            }
            List<List<End>> all = read(dsg, () -> access.follow(dsg, starts, whole));
            for (int limit : new int[] { 1, 2, 5 }) {
                for (int i = 0; i < starts.size(); i++) {
                    List<End> list = all.get(i);
                    Node start = starts.get(i);

                    // When
                    List<End> paged = new ArrayList<>();
                    for (int offset = 0; offset <= list.size(); offset += limit) {
                        Path page = whole.page(offset, limit);
                        paged.addAll(read(dsg, () -> access.follow(dsg, List.of(start), page)).get(0));
                    }

                    // Then
                    Assert.assertEquals(paged, list, "pages of " + limit + ", start " + i + ", " + whole);
                }
            }
        }
    }

    @Test
    public void givenNoStarts_whenFollowing_thenNothing() {
        // Given
        DatasetGraph dsg = createDataset(testQuads());
        GraphAccess access = createAccess(dsg);
        Path path = Path.of(Step.out(KNOWS));

        // When and Then
        Assert.assertEquals(read(dsg, () -> access.follow(dsg, List.of(), path)), List.of());
        Assert.assertEquals(read(dsg, () -> access.countFollow(dsg, List.of(), path)).length, 0);
    }

    @Test
    public void givenTwoSteps_whenFollowingFromTheHub_thenTheMiddleIsNotReturned() {
        // Given: the hub knows or likes n0..n24, and each of them knows or likes the hub back
        DatasetGraph dsg = createDataset(testQuads());
        GraphAccess access = createAccess(dsg);
        Path there = Path.of(Step.out(KNOWS), Step.out(KNOWS));

        // When
        List<End> ends = read(dsg, () -> access.follow(dsg, List.of(HUB), there)).get(0);
        List<End> excluded = read(dsg, () -> access.follow(dsg, List.of(HUB), there.excludingStart())).get(0);

        // Then
        Assert.assertEquals(ends, List.of(new End(HUB, null, 0, 0)));
        Assert.assertEquals(excluded, List.of());
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void givenAPathWithOneBranch_whenCreated_thenRejected() {
        Path.of(Step.out()).branches(List.of(Step.out()));
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void givenBranchesAndALimit_whenCreated_thenRejected() {
        Path.of(Step.out()).branches(List.of(Step.out()), List.of(Step.in())).page(0, 5);
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void givenAWildcardStart_whenFollowing_thenRejected() {
        // Given
        DatasetGraph dsg = createDataset(testQuads());
        GraphAccess access = createAccess(dsg);

        // When and Then
        read(dsg, () -> access.follow(dsg, List.of(Node.ANY), Path.of(Step.out())));
    }
}
