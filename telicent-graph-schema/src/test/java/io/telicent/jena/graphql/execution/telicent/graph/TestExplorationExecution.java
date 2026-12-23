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
package io.telicent.jena.graphql.execution.telicent.graph;

import org.apache.jena.graph.NodeFactory;
import org.apache.jena.sparql.core.DatasetGraphFactory;
import org.apache.jena.sparql.core.Quad;
import org.apache.jena.system.Txn;
import org.testng.Assert;
import org.apache.jena.tdb2.DatabaseMgr;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import java.util.Map;
import java.util.List;
import org.apache.jena.graph.Node;
import org.apache.jena.sparql.core.DatasetGraphFilteredView;

public class TestExplorationExecution {
    @DataProvider public Object[][] stores() {
        return new Object[][] { { false }, { true } };
    }

    @Test(dataProvider = "stores")
    public void exposesBothOperationsInSmartGraphSchema(boolean tdb) throws Exception {
        var dataset = tdb ? DatabaseMgr.createDatasetGraph() : DatasetGraphFactory.createTxnMem();
        try {
            Txn.executeWrite(dataset, () -> dataset.add(Quad.create(Quad.defaultGraphNodeGenerated,
                    NodeFactory.createURI("urn:a"), NodeFactory.createURI("urn:p"), NodeFactory.createURI("urn:b"))));
            var executor = new TelicentGraphExecutor(dataset);
            var result = executor.execute("""
                    { shortestPath(from: "urn:a", to: "urn:b") { status length edges { predicate } }
                      neighbourhood(node: "urn:a") { status nodes { value } }
                      allPaths(from: "urn:a", to: "urn:b") { status paths { length nodes { value } } } }
                    """);
            Assert.assertTrue(result.getErrors().isEmpty(), result.getErrors().toString());
            Map<String, Object> data = result.getData();
            Assert.assertEquals(((Map<?, ?>)data.get("shortestPath")).get("status"), "FOUND");
            Assert.assertEquals(((Map<?, ?>)data.get("neighbourhood")).get("status"), "COMPLETE");
            Assert.assertEquals(((Map<?, ?>)data.get("allPaths")).get("status"), "FOUND");
        } finally {
            dataset.close();
        }
    }
    @Test(dataProvider = "stores")
    public void authorisedViewExcludesHiddenShortcutsAndIntermediateNodes(boolean tdb) throws Exception {
        var raw = tdb ? DatabaseMgr.createDatasetGraph() : DatasetGraphFactory.createTxnMem();
        try {
            Node a = NodeFactory.createURI("urn:a");
            Node b = NodeFactory.createURI("urn:b");
            Node c = NodeFactory.createURI("urn:c");
            Node hidden = NodeFactory.createURI("urn:hidden");
            Node p = NodeFactory.createURI("urn:p");
            Node secret = NodeFactory.createURI("urn:secretPredicate");
            Txn.executeWrite(raw, () -> {
                raw.add(Quad.create(Quad.defaultGraphNodeGenerated, a, p, b));
                raw.add(Quad.create(Quad.defaultGraphNodeGenerated, b, p, c));
                // All statements share a graph: visibility is per record, not just graph selection.
                raw.add(Quad.create(Quad.defaultGraphNodeGenerated, a, secret, c));
                raw.add(Quad.create(Quad.defaultGraphNodeGenerated, a, secret, hidden));
                raw.add(Quad.create(Quad.defaultGraphNodeGenerated, hidden, secret, c));
            });
            String query = """
                    { shortestPath(from: "urn:a", to: "urn:c") { status length nodes { value } }
                      allPaths(from: "urn:a", to: "urn:c") { status paths { length nodes { value } } }
                      neighbourhood(node: "urn:a", depth: 2) { status nodes { value } edges { predicate } } }
                    """;
            var unrestricted = new TelicentGraphExecutor(raw).execute(query);
            Assert.assertTrue(unrestricted.getErrors().isEmpty());
            Map<?, ?> rawData = unrestricted.getData();
            Assert.assertEquals(((Map<?, ?>) rawData.get("shortestPath")).get("length"), 1);
            var authorised = new DatasetGraphFilteredView(raw, quad -> !quad.getPredicate().equals(secret), List.of());
            var result = new TelicentGraphExecutor(authorised).execute(query);
            Assert.assertTrue(result.getErrors().isEmpty(), result.getErrors().toString());
            Map<?, ?> data = result.getData();
            List<Map<String, String>> visibleRoute = List.of(Map.of("value", "urn:a"),
                    Map.of("value", "urn:b"), Map.of("value", "urn:c"));
            Map<?, ?> shortest = (Map<?, ?>) data.get("shortestPath");
            Assert.assertEquals(shortest.get("status"), "FOUND");
            Assert.assertEquals(shortest.get("length"), 2);
            Assert.assertEquals(shortest.get("nodes"), visibleRoute);
            Map<?, ?> all = (Map<?, ?>) data.get("allPaths");
            Assert.assertEquals(all.get("status"), "FOUND");
            List<?> paths = (List<?>) all.get("paths");
            Assert.assertEquals(paths.size(), 1);
            Assert.assertEquals(((Map<?, ?>) paths.getFirst()).get("nodes"), visibleRoute);
            Map<?, ?> neighbourhood = (Map<?, ?>) data.get("neighbourhood");
            Assert.assertEquals(neighbourhood.get("status"), "COMPLETE");
            Assert.assertEquals(neighbourhood.get("nodes"), visibleRoute);
            Assert.assertEquals(neighbourhood.get("edges"), List.of(Map.of("predicate", "urn:p"), Map.of("predicate", "urn:p")));
        } finally {
            raw.close();
        }
    }

}
