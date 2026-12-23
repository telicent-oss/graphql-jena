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

import org.apache.jena.graph.Node;
import org.apache.jena.graph.NodeFactory;
import org.apache.jena.query.QueryBuildException;
import org.apache.jena.query.QueryExecException;
import org.apache.jena.sparql.core.DatasetGraph;
import org.apache.jena.sparql.core.DatasetGraphFactory;
import org.apache.jena.sparql.core.DatasetGraphFilteredView;
import org.apache.jena.sparql.core.Quad;
import org.apache.jena.sparql.exec.QueryExec;
import org.apache.jena.sparql.exec.RowSet;
import org.apache.jena.sparql.engine.binding.Binding;
import org.apache.jena.system.Txn;
import org.testng.Assert;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

import java.util.*;

public class TestPathPropertyFunctions {
    private static final String PREFIX = "PREFIX path: <" + PathPropertyFunctions.NS + ">\n";

    @BeforeClass public void register() {
        PathPropertyFunctions.register();
        PathPropertyFunctions.register();
    }

    private static Node n(String value) { return NodeFactory.createURI("urn:" + value); }

    /** a->b->c (b->c in graph g), a->c via "shortcut" in graph secret, c->d, a label literal. */
    private static DatasetGraph dataset() {
        DatasetGraph ds = DatasetGraphFactory.createTxnMem();
        Txn.executeWrite(ds, () -> {
            ds.add(Quad.create(Quad.defaultGraphNodeGenerated, n("a"), n("p"), n("b")));
            ds.add(Quad.create(n("g"), n("b"), n("p"), n("c")));
            ds.add(Quad.create(n("secret"), n("a"), n("shortcut"), n("c")));
            ds.add(Quad.create(Quad.defaultGraphNodeGenerated, n("c"), n("p"), n("d")));
            ds.add(Quad.create(Quad.defaultGraphNodeGenerated, n("a"), n("label"), NodeFactory.createLiteralString("A")));
        });
        return ds;
    }

    /**
     * Hides the secret graph with the filtered view class that RDF-ABAC's request datasets use. (ARQ unwraps a plain
     * DatasetGraphWrapper before running a query, but keeps a filtered view.)
     */
    private static DatasetGraph filtered(DatasetGraph raw) {
        return new DatasetGraphFilteredView(raw, q -> !q.getGraph().equals(n("secret")), List.of(n("g")));
    }

    private static List<Binding> select(DatasetGraph ds, String query) {
        List<Binding> rows = new ArrayList<>();
        Txn.executeRead(ds, () -> {
            try (QueryExec exec = QueryExec.dataset(ds).query(PREFIX + query).build()) {
                RowSet rs = exec.select();
                rs.forEachRemaining(rows::add);
            }
        });
        return rows;
    }

    private static List<Node> column(List<Binding> rows, String variable) {
        return rows.stream().map(b -> b.get(variable)).toList();
    }

    private static Node integer(int i) {
        return NodeFactory.createLiteralDT(Integer.toString(i), org.apache.jena.datatypes.xsd.XSDDatatype.XSDinteger);
    }

    @Test public void shortestReturnsOneRowPerNodeAndUsesTheQueryDataset() {
        String query = """
                SELECT * { (<urn:a> <urn:c>) path:shortest (?len ?i ?node ?pred ?graph ?dir) } ORDER BY ?i
                """;
        List<Binding> raw = select(dataset(), query);
        Assert.assertEquals(column(raw, "node"), List.of(n("a"), n("c")));
        Assert.assertEquals(raw.get(1).get("pred"), n("shortcut"));

        List<Binding> rows = select(filtered(dataset()), query);
        Assert.assertEquals(column(rows, "node"), List.of(n("a"), n("b"), n("c")));
        Assert.assertEquals(column(rows, "len"), List.of(integer(2), integer(2), integer(2)));
        Assert.assertEquals(column(rows, "i"), List.of(integer(0), integer(1), integer(2)));
        Binding start = rows.getFirst();
        Assert.assertFalse(start.contains("pred") || start.contains("graph") || start.contains("dir"));
        Assert.assertFalse(rows.get(1).contains("graph"), "default graph is unbound");
        Assert.assertEquals(rows.get(2).get("graph"), n("g"));
        Assert.assertEquals(rows.get(2).get("dir").getLiteralLexicalForm(), "OUT");
    }

    @Test public void shortestTakesHopsDirectionAndPredicatesAndJoinsWithBindings() {
        DatasetGraph ds = dataset();
        Assert.assertTrue(select(ds, "SELECT * { (<urn:a> <urn:d> 1) path:shortest (?len) }").isEmpty());
        Assert.assertEquals(select(ds, "SELECT * { (<urn:d> <urn:a> 3 'in') path:shortest (?len ?i ?n) }").size(), 3);
        List<Binding> viaP = select(ds, "SELECT ?n { (<urn:a> <urn:c> 3 'OUT' <urn:p>) path:shortest (?l ?i ?n) }");
        Assert.assertEquals(viaP.size(), 3);
        List<Binding> joined = select(ds, """
                SELECT ?to ?len { VALUES ?to { <urn:b> <urn:d> <urn:missing> } (<urn:a> ?to) path:shortest (?len 0) }
                """);
        Map<Node, Node> lengths = new HashMap<>();
        joined.forEach(b -> lengths.put(b.get("to"), b.get("len")));
        Assert.assertEquals(lengths, Map.of(n("b"), integer(1), n("d"), integer(2)));
    }

    @Test public void allAndAllShortestNumberTheirPaths() {
        DatasetGraph ds = dataset();
        List<Binding> all = select(ds, """
                SELECT * { (<urn:a> <urn:c> 3) path:all (?path ?len ?i ?node) } ORDER BY ?path ?i
                """);
        Assert.assertEquals(column(all, "path"),
                            List.of(integer(0), integer(0), integer(1), integer(1), integer(1)));
        Assert.assertEquals(all.get(1).get("node"), n("c"));
        List<Binding> shortest = select(ds, "SELECT * { (<urn:a> <urn:c> 3) path:allShortest (?path ?len) }");
        Assert.assertEquals(new HashSet<>(column(shortest, "len")), Set.of(integer(1)));
        List<Binding> limited = select(ds, "SELECT * { (<urn:a> <urn:c> 3 1) path:all (?path ?len ?i ?n ?pred ?g ?dir ?status ?reason) }");
        Assert.assertEquals(column(limited, "len"), List.of(integer(1), integer(1)));
        List<Binding> filtered = select(filtered(ds), "SELECT * { (<urn:a> <urn:c>) path:all (?path ?len) }");
        Assert.assertEquals(new HashSet<>(column(filtered, "len")), Set.of(integer(2)));
        Assert.assertEquals(select(ds, "SELECT * { (<urn:a> <urn:a>) path:all (?path ?len ?i ?node) }").size(), 1);
    }

    @Test public void neighbourhoodReturnsResourceStatements() {
        List<Binding> rows = select(filtered(dataset()), """
                SELECT * { (<urn:b> 1) path:neighbourhood (?s ?p ?o ?g ?dir) }
                """);
        Set<List<Node>> edges = new HashSet<>();
        rows.forEach(b -> edges.add(List.of(b.get("s"), b.get("o"), b.get("dir"))));
        Assert.assertEquals(edges, Set.of(List.of(n("b"), n("c"), NodeFactory.createLiteralString("OUT")),
                                          List.of(n("a"), n("b"), NodeFactory.createLiteralString("IN"))));
        Assert.assertEquals(select(dataset(), "SELECT * { (<urn:a> 2 'OUT' <urn:p>) path:neighbourhood (?s) }").size(),
                            2);
        Assert.assertTrue(select(dataset(), "SELECT * { (<urn:a> 0) path:neighbourhood (?s) }").isEmpty());
    }

    @Test public void constantOutputsFilterRows() {
        List<Binding> rows = select(filtered(dataset()), """
                SELECT ?node { (<urn:a> <urn:c>) path:shortest (?len 1 ?node) }
                """);
        Assert.assertEquals(column(rows, "node"), List.of(n("b")));
        // A repeated variable must take the same value in both places
        Assert.assertTrue(select(dataset(), """
                SELECT * { (<urn:a> <urn:c>) path:shortest (?len ?i ?n ?len) }
                """).isEmpty());
        Assert.assertEquals(select(dataset(), """
                SELECT * { (<urn:a> <urn:c>) path:shortest (?x ?x) }
                """).size(), 1);
    }

    @Test public void limitsRaiseErrorsRatherThanLookingLikeNoPath() {
        DatasetGraph ds = DatasetGraphFactory.createTxnMem();
        Txn.executeWrite(ds, () -> {
            for (int i = 0; i < PathPropertyFunctions.MAX_NODES + 10; i++) {
                ds.add(Quad.create(Quad.defaultGraphNodeGenerated, n("hub"), n("p"), n("leaf" + i)));
            }
        });
        for (String query : List.of("SELECT * { (<urn:hub> <urn:missing> 2) path:shortest (?l) }",
                                    "SELECT * { (<urn:leaf1> <urn:hub> 2 10 'BOTH') path:all (?p) }",
                                    "SELECT * { (<urn:hub>) path:neighbourhood (?s) }")) {
            try {
                select(ds, query);
                Assert.fail("Expected a limit error for " + query);
            } catch (QueryExecException e) {
                Assert.assertTrue(e.getMessage().contains("MAX_"), e.getMessage());
            }
        }
    }

    @Test public void statusReportsTruncationAndEmptyResults() {
        DatasetGraph ds = dataset();
        try {
            // Two parallel shortest paths make both multiple-path functions truncate.
            Txn.executeWrite(ds, () -> ds.add(Quad.create(n("secret"), n("a"), n("other"), n("c"))));
            for (String function : List.of("all", "allShortest")) {
                String input = "(<urn:a> <urn:c> 3 1) path:" + function;
                List<Binding> rows = select(ds, "SELECT * { " + input
                        + " (?path ?len ?i ?n ?p ?g ?d ?status ?reason) }");
                Assert.assertEquals(rows.size(), 2);
                for (Binding row : rows) {
                    Assert.assertEquals(row.get("status").getLiteralLexicalForm(), "LIMIT_REACHED");
                    Assert.assertEquals(row.get("reason").getLiteralLexicalForm(), "MAX_PATHS");
                }
                Assert.assertThrows(QueryExecException.class,
                        () -> select(ds, "SELECT * { " + input + " (?path) }"));
            }
            for (String function : List.of("shortest", "all", "allShortest")) {
                String outputs = function.equals("shortest") ? "?l ?i ?n ?p ?g ?d" : "?path ?l ?i ?n ?p ?g ?d";
                List<Binding> rows = select(ds, "SELECT * { (<urn:a> <urn:missing>) path:" + function
                        + " (" + outputs + " ?status ?reason) }");
                Assert.assertEquals(rows.size(), 1);
                Assert.assertEquals(rows.getFirst().get("status").getLiteralLexicalForm(), "NOT_FOUND");
                Assert.assertFalse(rows.getFirst().contains("n"));
                Assert.assertFalse(rows.getFirst().contains("reason"));
            }
            List<Binding> empty = select(ds, "SELECT * { (<urn:a> 0) path:neighbourhood (?s ?p ?o ?g ?d ?status ?reason) }");
            Assert.assertEquals(empty.size(), 1);
            Assert.assertEquals(empty.getFirst().get("status").getLiteralLexicalForm(), "COMPLETE");
        } finally {
            ds.close();
        }
    }

    @Test public void statusPreservesPartialNeighbourhoodOnResourceLimit() {
        DatasetGraph ds = DatasetGraphFactory.createTxnMem();
        try {
            Txn.executeWrite(ds, () -> {
                for (int i = 0; i < PathPropertyFunctions.MAX_NODES + 1; i++) {
                    ds.add(Quad.create(Quad.defaultGraphNodeGenerated, n("hub"), n("p"), n("leaf" + i)));
                }
            });
            List<Binding> rows = select(ds, "SELECT * { (<urn:hub>) path:neighbourhood (?s ?p ?o ?g ?d ?status ?reason) }");
            Assert.assertEquals(rows.size(), PathPropertyFunctions.MAX_NODES - 1);
            Assert.assertTrue(rows.stream().allMatch(row ->
                    row.get("status").getLiteralLexicalForm().equals("LIMIT_REACHED")
                    && row.get("reason").getLiteralLexicalForm().equals("MAX_NODES")));
            List<Binding> noPaths = select(ds, "SELECT * { (<urn:leaf1> <urn:hub> 2 10 'BOTH') path:all"
                    + " (?path ?l ?i ?n ?p ?g ?d ?status ?reason) }");
            Assert.assertEquals(noPaths.size(), 1);
            Assert.assertEquals(noPaths.getFirst().get("status").getLiteralLexicalForm(), "LIMIT_REACHED");
            Assert.assertFalse(noPaths.getFirst().contains("path"));
        } finally {
            ds.close();
        }
    }

    @Test public void namedGraphFiltersEveryFunctionAndMatchesGraphql() throws Exception {
        DatasetGraph ds = dataset();
        try {
            for (String function : List.of("shortest", "all", "allShortest")) {
                String inputs = function.equals("shortest") ? "3 'OUT'" : "3 10 'OUT'";
                String outputs = function.equals("shortest") ? "?l ?i ?n ?p ?g ?d" : "?path ?l ?i ?n ?p ?g ?d";
                List<Binding> rows = select(ds, "SELECT * { (<urn:a> <urn:c> " + inputs
                        + " path:graph <urn:secret> <urn:shortcut>) path:" + function + " (" + outputs + ") } ORDER BY ?i");
                Assert.assertEquals(column(rows, "n"), List.of(n("a"), n("c")));
                Assert.assertEquals(rows.getLast().get("g"), n("secret"));
                Assert.assertTrue(select(ds, "SELECT * { (<urn:a> <urn:c> " + inputs
                        + " path:graph <urn:g>) path:" + function + " (" + outputs + ") }").isEmpty());
            }
            List<Binding> rows = select(ds, "SELECT * { (<urn:a> 2 'OUT' path:graph <urn:secret>) path:neighbourhood (?s ?p ?o ?g) }");
            Assert.assertEquals(rows.size(), 1);
            Assert.assertEquals(rows.getFirst().get("g"), n("secret"));
            var execution = new io.telicent.jena.graphql.execution.TraversalExecutor(ds).execute("""
                    { shortestPath(from: "urn:a", to: "urn:c", graph: "urn:secret", predicates: ["urn:shortcut"])
                      { length nodes { value } edges { graph } } }
                    """);
            Assert.assertTrue(execution.getErrors().isEmpty(), execution.getErrors().toString());
            Map<?, ?> path = (Map<?, ?>) ((Map<?, ?>) execution.getData()).get("shortestPath");
            Assert.assertEquals(path.get("length"), 1);
            Assert.assertEquals(((List<?>) path.get("nodes")).size(), 2);
            Assert.assertEquals(((Map<?, ?>) ((List<?>) path.get("edges")).getFirst()).get("graph"), "urn:secret");
            for (String filter : List.of("path:graph", "path:graph 'bad'", "path:graph <urn:g> path:graph <urn:secret>")) {
                Assert.assertThrows(QueryExecException.class, () -> select(ds,
                        "SELECT * { (<urn:a> 1 'OUT' " + filter + ") path:neighbourhood (?s) }"));
            }
        } finally {
            ds.close();
        }
    }

    @Test public void invalidArgumentsAreQueryErrors() {
        DatasetGraph ds = dataset();
        for (String query : List.of("SELECT * { (?unbound <urn:c>) path:shortest (?l) }",
                                    "SELECT * { (<urn:a> 'c') path:shortest (?l) }",
                                    "SELECT * { (<urn:a> <urn:c> 'x') path:shortest (?l) }",
                                    "SELECT * { (<urn:a> <urn:c> 11) path:shortest (?l) }",
                                    "SELECT * { (<urn:a> <urn:c> 99999999999) path:shortest (?l) }",
                                    "SELECT * { (<urn:a> <urn:c> 2 'SIDEWAYS') path:shortest (?l) }",
                                    "SELECT * { (<urn:a> <urn:c> 2 'OUT' 'p') path:shortest (?l) }",
                                    "SELECT * { (<urn:a> <urn:c> 2 0) path:all (?l) }",
                                    "SELECT * { (<urn:a> 1 1) path:neighbourhood (?s) }")) {
            Assert.assertThrows(query, QueryExecException.class, () -> select(ds, query));
        }
        for (String query : List.of("SELECT * { (<urn:a>) path:shortest (?l) }",
                                    "SELECT * { (<urn:a> <urn:c>) path:shortest (?a ?b ?c ?d ?e ?f ?g ?h ?i) }",
                                    "SELECT * { <urn:a> path:neighbourhood (?s) }",
                                    "SELECT * { (<urn:a>) path:neighbourhood () }")) {
            Assert.assertThrows(query, QueryBuildException.class, () -> select(ds, query));
        }
    }
}
