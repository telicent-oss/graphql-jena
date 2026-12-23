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
package io.telicent.jena.graphql.exploration;

import io.telicent.jena.graphql.execution.TraversalExecutor;
import org.apache.jena.atlas.iterator.Iter;
import org.apache.jena.graph.Node;
import org.apache.jena.graph.NodeFactory;
import org.apache.jena.sparql.core.*;
import org.apache.jena.system.Txn;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.*;
import static io.telicent.jena.graphql.exploration.GraphExploration.*;

public class TestGraphExploration {
    private static Node n(String value) { return iri("urn:" + value); }
    private static Options options(int hops, Direction direction) {
        return new Options(hops, direction, List.of(), null, 100, 100, 1000, 5000);
    }
    private static DatasetGraph dataset() {
        DatasetGraph ds = DatasetGraphFactory.createTxnMem();
        Txn.executeWrite(ds, () -> {
            ds.add(Quad.create(Quad.defaultGraphNodeGenerated, n("a"), n("p"), n("b")));
            ds.add(Quad.create(n("g"), n("b"), n("p"), n("c")));
            ds.add(Quad.create(Quad.defaultGraphNodeGenerated, n("c"), n("p"), n("a")));
            ds.add(Quad.create(Quad.defaultGraphNodeGenerated, n("a"), n("label"), NodeFactory.createLiteralString("A")));
        });
        return ds;
    }

    @Test public void shortestPathRetainsGraphAndOrder() {
        Result result = shortestPath(dataset(), n("a"), n("c"), options(3, Direction.OUT));
        Assert.assertEquals(result.status(), Status.FOUND);
        Assert.assertEquals(result.nodes(), List.of(n("a"), n("b"), n("c")));
        Assert.assertEquals(result.edges().get(1).quad().getGraph(), n("g"));
    }

    @Test public void incomingAndBothTraverseReverseEdges() {
        for (Direction direction : List.of(Direction.IN, Direction.BOTH)) {
            Result result = shortestPath(dataset(), n("a"), n("c"), options(1, direction));
            Assert.assertEquals(result.nodes(), List.of(n("a"), n("c")));
            Assert.assertEquals(result.edges().getFirst().direction(), Direction.IN);
        }
    }

    @Test public void neighbourhoodBoundsDepthAndHandlesCycles() {
        Result oneHop = neighbourhood(dataset(), n("a"), options(1, Direction.OUT));
        Assert.assertEquals(oneHop.status(), Status.COMPLETE);
        Assert.assertEquals(new HashSet<>(oneHop.nodes()), Set.of(n("a"), n("b")));
        Result cycle = neighbourhood(dataset(), n("a"), options(10, Direction.OUT));
        Assert.assertEquals(cycle.nodes().size(), 3);
        Assert.assertEquals(cycle.edges().size(), 3);
    }

    @Test public void filteredShortcutDoesNotHideLongerVisiblePath() {
        DatasetGraph raw = dataset();
        Txn.executeWrite(raw, () -> raw.add(Quad.create(n("secret"), n("a"), n("shortcut"), n("c"))));
        DatasetGraph filtered = new DatasetGraphWrapper(raw) {
            @Override public Iterator<Quad> find(Node g, Node s, Node p, Node o) {
                return Iter.filter(super.find(g, s, p, o), q -> !q.getGraph().equals(n("secret")));
            }
        };
        Result result = shortestPath(filtered, n("a"), n("c"), options(3, Direction.OUT));
        Assert.assertEquals(result.nodes(), List.of(n("a"), n("b"), n("c")));
        Assert.assertTrue(result.edges().stream().noneMatch(e -> e.quad().getGraph().equals(n("secret"))));
    }

    @Test public void hiddenEndpointsAreNotEchoedAndSameEndpointNeedsVisibleEvidence() {
        DatasetGraph raw = dataset();
        DatasetGraph hidden = new DatasetGraphWrapper(raw) {
            @Override public Iterator<Quad> find(Node g, Node s, Node p, Node o) {
                return Collections.emptyIterator();
            }
        };
        Result result = shortestPath(hidden, n("a"), n("a"), options(0, Direction.OUT));
        Assert.assertEquals(result.status(), Status.NOT_FOUND);
        Assert.assertTrue(result.nodes().isEmpty());
        Assert.assertTrue(neighbourhood(hidden, n("a"), options(1, Direction.BOTH)).nodes().isEmpty());
        Assert.assertEquals(shortestPath(raw, n("a"), n("a"), options(0, Direction.OUT)).status(), Status.FOUND);
    }

    @Test public void filtersAndHopBoundsConstrainTheSearch() {
        Assert.assertEquals(shortestPath(dataset(), n("a"), n("c"), options(1, Direction.OUT)).status(), Status.NOT_FOUND);
        Assert.assertEquals(shortestPath(dataset(), n("a"), n("missing"), options(5, Direction.OUT)).status(), Status.NOT_FOUND);
        Options graph = new Options(3, Direction.OUT, List.of(), n("g"), 100, 100, 1000, 5000);
        Assert.assertEquals(shortestPath(dataset(), n("a"), n("c"), graph).status(), Status.NOT_FOUND);
        Options predicates = new Options(3, Direction.OUT, List.of(n("other")), null, 100, 100, 1000, 5000);
        Assert.assertEquals(shortestPath(dataset(), n("a"), n("c"), predicates).status(), Status.NOT_FOUND);
    }

    @Test public void exhaustedBudgetsAreNotReportedAsNoPath() {
        for (Options budget : List.of(
                new Options(5, Direction.OUT, List.of(), null, 1, 100, 1000, 5000),
                new Options(5, Direction.OUT, List.of(), null, 100, 1, 1000, 5000),
                new Options(5, Direction.OUT, List.of(), null, 100, 100, 1, 5000))) {
            Result result = shortestPath(dataset(), n("a"), n("c"), budget);
            Assert.assertEquals(result.status(), Status.LIMIT_REACHED);
            Assert.assertNotNull(result.limitReason());
        }
    }

    @Test public void cancellationDoesNotBecomeNoPath() {
        Thread.currentThread().interrupt();
        try {
            Result result = shortestPath(dataset(), n("a"), n("c"), options(5, Direction.OUT));
            Assert.assertEquals(result.status(), Status.LIMIT_REACHED);
            Assert.assertEquals(result.limitReason(), "CANCELLED");
        } finally {
            Thread.interrupted();
        }
    }

    @Test public void preservesParallelGraphEdgesAndTraversesBlankNodes() {
        DatasetGraph ds = DatasetGraphFactory.createTxnMem();
        Node blank = NodeFactory.createBlankNode("middle");
        Txn.executeWrite(ds, () -> {
            ds.add(Quad.create(n("g1"), n("a"), n("p"), blank));
            ds.add(Quad.create(n("g2"), n("a"), n("p"), blank));
            ds.add(Quad.create(n("g1"), blank, n("p"), n("b")));
        });
        Result result = neighbourhood(ds, n("a"), options(1, Direction.OUT));
        Assert.assertEquals(result.edges().size(), 2);
        Assert.assertEquals(result.nodes(), List.of(n("a"), blank));
        Assert.assertEquals(shortestPath(ds, n("a"), n("b"), options(2, Direction.OUT)).nodes(),
                            List.of(n("a"), blank, n("b")));
    }

    @Test public void timeoutIsReportedAfterSlowStorageReturns() {
        DatasetGraph slow = new DatasetGraphWrapper(dataset()) {
            @Override public Iterator<Quad> find(Node g, Node s, Node p, Node o) {
                long until = System.nanoTime() + 5_000_000L;
                while (System.nanoTime() - until < 0) {
                    Thread.onSpinWait();
                }
                return super.find(g, s, p, o);
            }
        };
        Result result = shortestPath(slow, n("a"), n("c"),
                new Options(5, Direction.OUT, List.of(), null, 100, 100, 1000, 1));
        Assert.assertEquals(result.status(), Status.LIMIT_REACHED);
        Assert.assertEquals(result.limitReason(), "TIMEOUT");
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void rejectsExcessiveHopLimit() { options(11, Direction.OUT); }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void rejectsRelativeIri() { iri("relative"); }

    @Test public void graphqlOperationsUseDefaultsAndSerializeEvidence() throws Exception {
        TraversalExecutor executor = new TraversalExecutor(dataset());
        var result = executor.execute("""
                { shortestPath(from: "urn:a", to: "urn:c") {
                    status length nodes { kind value } edges { graph direction subject { value } object { value } }
                  }
                  neighbourhood(node: "urn:a", depth: 1, direction: OUT) { status nodes { value } }
                }
                """);
        Assert.assertTrue(result.getErrors().isEmpty(), result.getErrors().toString());
        Map<String, Object> data = result.getData();
        Map<?, ?> path = (Map<?, ?>) data.get("shortestPath");
        Assert.assertEquals(path.get("status"), "FOUND");
        Assert.assertEquals(path.get("length"), 2);
        Assert.assertEquals(((List<?>)path.get("edges")).size(), 2);
        Assert.assertEquals(((Map<?, ?>)((List<?>)path.get("edges")).get(1)).get("graph"), "urn:g");
    }

    @Test public void graphqlRejectsInvalidArguments() throws Exception {
        var executor = new TraversalExecutor(dataset());
        Assert.assertFalse(executor.execute("""
                { neighbourhood(node: "urn:a", depth: 99) { status } }
                """).getErrors().isEmpty());
    }

    // ---- allPaths

    /** a->d directly, via b, via c, and via b then c; plus b->a so that cycles are available. */
    private static DatasetGraph diamond() {
        DatasetGraph ds = DatasetGraphFactory.createTxnMem();
        Txn.executeWrite(ds, () -> {
            for (String[] t : new String[][] { { "a", "d" }, { "a", "b" }, { "b", "d" }, { "a", "c" }, { "c", "d" },
                                               { "b", "c" }, { "b", "a" } }) {
                ds.add(Quad.create(Quad.defaultGraphNodeGenerated, n(t[0]), n("p"), n(t[1])));
            }
        });
        return ds;
    }

    private static List<List<Node>> nodes(PathsResult result) {
        return result.paths().stream().map(Path::nodes).toList();
    }

    @Test public void allPathsAreSimpleAndShortestFirst() {
        PathsResult result = allPaths(diamond(), n("a"), n("d"), options(3, Direction.OUT), 10, false);
        Assert.assertEquals(result.status(), Status.FOUND);
        Assert.assertNull(result.limitReason());
        Assert.assertEquals(nodes(result).getFirst(), List.of(n("a"), n("d")));
        Assert.assertEquals(new HashSet<>(nodes(result).subList(1, 3)),
                            Set.of(List.of(n("a"), n("b"), n("d")), List.of(n("a"), n("c"), n("d"))));
        Assert.assertEquals(nodes(result).get(3), List.of(n("a"), n("b"), n("c"), n("d")));
        Assert.assertEquals(result.paths().stream().map(Path::length).toList(), List.of(1, 2, 2, 3));
        for (Path path : result.paths()) {
            Assert.assertEquals(new HashSet<>(path.nodes()).size(), path.nodes().size(), "repeated node");
            Assert.assertEquals(path.edges().size(), path.nodes().size() - 1);
        }
    }

    @Test public void allPathsRespectHopsAndShortestOnly() {
        Assert.assertEquals(nodes(allPaths(diamond(), n("a"), n("d"), options(1, Direction.OUT), 10, false)),
                            List.of(List.of(n("a"), n("d"))));
        Assert.assertEquals(allPaths(diamond(), n("a"), n("d"), options(2, Direction.OUT), 10, false).paths().size(), 3);
        Assert.assertEquals(nodes(allPaths(diamond(), n("a"), n("d"), options(3, Direction.OUT), 10, true)),
                            List.of(List.of(n("a"), n("d"))));
        DatasetGraph ds = diamond();
        Txn.executeWrite(ds, () -> ds.delete(Quad.create(Quad.defaultGraphNodeGenerated, n("a"), n("p"), n("d"))));
        PathsResult shortest = allPaths(ds, n("a"), n("d"), options(3, Direction.OUT), 10, true);
        Assert.assertEquals(shortest.paths().size(), 2);
        shortest.paths().forEach(p -> Assert.assertEquals(p.length(), 2));
        Assert.assertEquals(allPaths(ds, n("a"), n("d"), options(0, Direction.OUT), 10, false).status(),
                            Status.NOT_FOUND);
    }

    @Test public void maxPathsIsOnlyReportedWhenMorePathsExist() {
        PathsResult limited = allPaths(diamond(), n("a"), n("d"), options(3, Direction.OUT), 2, false);
        Assert.assertEquals(limited.status(), Status.LIMIT_REACHED);
        Assert.assertEquals(limited.limitReason(), "MAX_PATHS");
        Assert.assertEquals(limited.paths().size(), 2);
        Assert.assertEquals(limited.paths().getFirst().length(), 1);
        PathsResult exact = allPaths(diamond(), n("a"), n("d"), options(3, Direction.OUT), 4, false);
        Assert.assertEquals(exact.status(), Status.FOUND);
        Assert.assertEquals(exact.paths().size(), 4);
    }

    @Test public void allPathsFollowIncomingAndBothDirections() {
        PathsResult in = allPaths(diamond(), n("d"), n("a"), options(3, Direction.IN), 10, false);
        Assert.assertEquals(in.paths().size(), 4);
        Assert.assertEquals(nodes(in).getFirst(), List.of(n("d"), n("a")));
        in.paths().forEach(p -> p.edges().forEach(e -> Assert.assertEquals(e.direction(), Direction.IN)));
        // Undirected, b-a is a second statement between a and b, so it gives its own paths
        PathsResult both = allPaths(diamond(), n("a"), n("b"), options(1, Direction.BOTH), 10, false);
        Assert.assertEquals(both.paths().size(), 2);
        Assert.assertEquals(both.paths().stream().map(p -> p.edges().getFirst().direction()).collect(
                java.util.stream.Collectors.toSet()), Set.of(Direction.OUT, Direction.IN));
    }

    @Test public void allPathsKeepParallelStatementsAndFilters() {
        DatasetGraph ds = DatasetGraphFactory.createTxnMem();
        Txn.executeWrite(ds, () -> {
            ds.add(Quad.create(n("g1"), n("a"), n("p"), n("b")));
            ds.add(Quad.create(n("g2"), n("a"), n("p"), n("b")));
            ds.add(Quad.create(n("g1"), n("a"), n("q"), n("b")));
        });
        Assert.assertEquals(allPaths(ds, n("a"), n("b"), options(1, Direction.OUT), 10, false).paths().size(), 3);
        Options p = new Options(1, Direction.OUT, List.of(n("p")), null, 100, 100, 1000, 5000);
        Assert.assertEquals(allPaths(ds, n("a"), n("b"), p, 10, false).paths().size(), 2);
        Options g = new Options(1, Direction.OUT, List.of(), n("g2"), 100, 100, 1000, 5000);
        PathsResult graph = allPaths(ds, n("a"), n("b"), g, 10, false);
        Assert.assertEquals(graph.paths().size(), 1);
        Assert.assertEquals(graph.paths().getFirst().edges().getFirst().quad().getGraph(), n("g2"));
    }

    @Test public void allPathsOnlyUseTheSuppliedDataset() {
        DatasetGraph raw = diamond();
        Txn.executeWrite(raw, () -> raw.add(Quad.create(n("secret"), n("a"), n("shortcut"), n("e"))));
        DatasetGraph filtered = new DatasetGraphWrapper(raw) {
            @Override public Iterator<Quad> find(Node g, Node s, Node p, Node o) {
                return Iter.filter(super.find(g, s, p, o), q -> !q.getGraph().equals(n("secret"))
                                                               && !q.getSubject().equals(n("c")));
            }
        };
        PathsResult result = allPaths(filtered, n("a"), n("d"), options(3, Direction.OUT), 10, false);
        Assert.assertEquals(nodes(result), List.of(List.of(n("a"), n("d")), List.of(n("a"), n("b"), n("d"))));
        Assert.assertEquals(allPaths(filtered, n("a"), n("e"), options(3, Direction.OUT), 10, false).status(),
                            Status.NOT_FOUND);
    }

    @Test public void allPathsZeroHopNeedsVisibleEvidence() {
        PathsResult self = allPaths(diamond(), n("a"), n("a"), options(3, Direction.OUT), 10, false);
        Assert.assertEquals(self.status(), Status.FOUND);
        Assert.assertEquals(nodes(self), List.of(List.of(n("a"))));
        PathsResult unknown = allPaths(diamond(), n("x"), n("x"), options(3, Direction.OUT), 10, false);
        Assert.assertEquals(unknown.status(), Status.NOT_FOUND);
        Assert.assertTrue(unknown.paths().isEmpty());
        Assert.assertEquals(allPaths(diamond(), n("x"), n("d"), options(3, Direction.OUT), 10, false).status(),
                            Status.NOT_FOUND);
    }

    @Test public void allPathsBudgetsAreNotReportedAsNoPath() {
        for (Options budget : List.of(
                new Options(3, Direction.OUT, List.of(), null, 1, 100, 1000, 5000),
                new Options(3, Direction.OUT, List.of(), null, 100, 1, 1000, 5000),
                new Options(3, Direction.OUT, List.of(), null, 100, 100, 1, 5000))) {
            PathsResult result = allPaths(diamond(), n("a"), n("d"), budget, 10, false);
            Assert.assertEquals(result.status(), Status.LIMIT_REACHED);
            Assert.assertNotNull(result.limitReason());
            Assert.assertTrue(result.paths().isEmpty());
        }
        PathsResult cancelled = allPaths(diamond(), n("a"), n("d"), options(3, Direction.OUT), 10, false, () -> true);
        Assert.assertEquals(cancelled.status(), Status.LIMIT_REACHED);
        Assert.assertEquals(cancelled.limitReason(), "CANCELLED");
        Result cancelledPath = shortestPath(diamond(), n("a"), n("d"), options(3, Direction.OUT), () -> true);
        Assert.assertEquals(cancelledPath.limitReason(), "CANCELLED");
        Assert.assertEquals(neighbourhood(diamond(), n("a"), options(1, Direction.OUT), () -> true).status(),
                            Status.LIMIT_REACHED);
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void allPathsRejectsExcessiveMaxPaths() {
        allPaths(diamond(), n("a"), n("d"), options(3, Direction.OUT), MAX_PATHS + 1, false);
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void allPathsRejectsLiteralTarget() {
        allPaths(diamond(), n("a"), NodeFactory.createLiteralString("d"), options(3, Direction.OUT), 10, false);
    }

    @Test public void graphqlAllPathsSerializesEachPath() throws Exception {
        var result = new TraversalExecutor(diamond()).execute("""
                { allPaths(from: "urn:a", to: "urn:d", maxHops: 3, maxPaths: 3) {
                    status limitReason examinedEdges
                    paths { length nodes { kind value } edges { predicate graph direction } }
                  }
                  shortest: allPaths(from: "urn:a", to: "urn:d", shortestOnly: true) { status paths { length } }
                }
                """);
        Assert.assertTrue(result.getErrors().isEmpty(), result.getErrors().toString());
        Map<String, Object> data = result.getData();
        Map<?, ?> all = (Map<?, ?>) data.get("allPaths");
        Assert.assertEquals(all.get("status"), "LIMIT_REACHED");
        Assert.assertEquals(all.get("limitReason"), "MAX_PATHS");
        List<?> paths = (List<?>) all.get("paths");
        Assert.assertEquals(paths.size(), 3);
        Map<?, ?> first = (Map<?, ?>) paths.getFirst();
        Assert.assertEquals(first.get("length"), 1);
        Assert.assertEquals(((List<?>) first.get("nodes")).size(), 2);
        Assert.assertNull(((Map<?, ?>) ((List<?>) first.get("edges")).getFirst()).get("graph"));
        Map<?, ?> shortest = (Map<?, ?>) data.get("shortest");
        Assert.assertEquals(shortest.get("status"), "FOUND");
        Assert.assertEquals(((List<?>) shortest.get("paths")).size(), 1);
    }

    @Test public void graphqlAllPathsRejectsInvalidArguments() throws Exception {
        var executor = new TraversalExecutor(diamond());
        Assert.assertFalse(executor.execute("""
                { allPaths(from: "urn:a", to: "urn:d", maxPaths: 0) { status } }
                """).getErrors().isEmpty());
        Assert.assertFalse(executor.execute("""
                { allPaths(from: "urn:a", to: "relative") { status } }
                """).getErrors().isEmpty());
    }
}
