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

import graphql.ExecutionResult;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.DataFetchingEnvironmentImpl;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.TypeDefinitionRegistry;
import io.telicent.jena.graphql.execution.AbstractDatasetExecutor;
import io.telicent.jena.graphql.schemas.models.EdgeDirection;
import org.apache.jena.graph.Node;
import org.apache.jena.graph.NodeFactory;
import org.apache.jena.sparql.core.DatasetGraph;
import org.apache.jena.sparql.core.DatasetGraphFactory;
import org.apache.jena.sparql.core.DatasetGraphWrapper;
import org.apache.jena.sparql.core.Quad;
import org.apache.jena.system.Txn;
import org.dataloader.DataLoaderRegistry;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;

/**
 * Verifies that {@link GraphAccessLoaders} answers a field for every node of a level with one call to
 * {@link GraphAccess#follow(DatasetGraph, List, Path)}, the first load included, and that a dataset without a
 * {@link GraphAccess} gets no loaders
 */
public class TestGraphAccessLoaders {

    private static final String EX = "https://example.org/";
    private static final Node LINK = NodeFactory.createURI(EX + "link");
    private static final Path LINKS = Path.of(Step.out(LINK));

    /** Records each call of follow */
    private static final class Recording extends DefaultGraphAccess {
        private final List<Integer> calls = new ArrayList<>();

        @Override
        public List<List<End>> follow(DatasetGraph dsg, List<Node> starts, Path path) {
            this.calls.add(starts.size());
            return super.follow(dsg, starts, path);
        }
    }

    /** Nodes with links, the links fetched through the loaders: Query.nodes, then Node.links, then Node.links again */
    private static final class LinksExecutor extends AbstractDatasetExecutor {
        LinksExecutor(DatasetGraph dsg) throws IOException {
            super(dsg);
        }

        @Override
        protected TypeDefinitionRegistry loadRawSchema() {
            return new SchemaParser().parse("""
                    type Query { nodes(n: Int): [N] }
                    type N { uri: String  links: [N] }
                    """);
        }

        @Override
        protected DataLoaderRegistry createDataLoaderRegistry(DatasetGraph dsg) {
            return GraphAccessLoaders.forDataset(dsg);
        }

        @Override
        protected RuntimeWiring.Builder buildRuntimeWiring() {
            return RuntimeWiring.newRuntimeWiring()
                                .type("Query", t -> t.dataFetcher("nodes", LinksExecutor::nodes))
                                .type("N", t -> t.dataFetcher("uri", env -> ((Node) env.getSource()).getURI())
                                                 .dataFetcher("links", LinksExecutor::links));
        }

        private static List<Node> nodes(DataFetchingEnvironment env) {
            return IntStream.range(0, env.getArgument("n")).mapToObj(TestGraphAccessLoaders::node).toList();
        }

        private static CompletableFuture<List<Node>> links(DataFetchingEnvironment env) {
            return GraphAccessLoaders.of(env)
                                     .follow(LINKS, env.getSource())
                                     .thenApply(ends -> ends.stream().map(End::node).toList());
        }

        @Override
        protected boolean extendsCoreSchema() {
            return false;
        }
    }

    private static Node node(int i) {
        return NodeFactory.createURI(EX + "n" + i);
    }

    private static DatasetGraph ring(int n, GraphAccess access) {
        DatasetGraph dsg = DatasetGraphFactory.createTxnMem();
        Txn.executeWrite(dsg, () -> {
            for (int i = 0; i < n; i++) {
                dsg.add(Quad.create(Quad.defaultGraphIRI, node(i), LINK, node((i + 1) % n)));
            }
        });
        if (access != null) {
            dsg.getContext().set(GraphAccess.SYMBOL, access);
        }
        return dsg;
    }

    @Test(timeOut = 20_000)
    public void givenAGraphAccess_whenFetchingAFieldOfManyNodes_thenEachLevelIsOneCallWithEveryNode() throws
            IOException {
        // Given
        Recording access = new Recording();
        LinksExecutor executor = new LinksExecutor(ring(30, access));

        // When
        ExecutionResult result = executor.execute("{ nodes(n: 30) { uri links { uri links { uri } } } }");

        // Then
        Assert.assertTrue(result.getErrors().isEmpty(), "Unexpected errors: " + result.getErrors());
        List<?> nodes = (List<?>) ((Map<?, ?>) result.getData()).get("nodes");
        Assert.assertEquals(nodes.size(), 30);
        Map<?, ?> first = (Map<?, ?>) nodes.get(0);
        Map<?, ?> next = (Map<?, ?>) ((List<?>) first.get("links")).get(0);
        Assert.assertEquals(next.get("uri"), EX + "n1");
        Assert.assertEquals(((Map<?, ?>) ((List<?>) next.get("links")).get(0)).get("uri"), EX + "n2");
        // One call with all 30 nodes, the first load included; the second level's nodes are the same 30 (a ring), so
        // they are answered from the request's cache with no second call
        Assert.assertEquals(access.calls, List.of(30));
    }

    @Test
    public void givenNoGraphAccess_whenCreatingLoaders_thenNone() {
        Assert.assertNull(GraphAccessLoaders.forDataset(ring(3, null)));
        Assert.assertNotNull(GraphAccessLoaders.forDataset(ring(3, new DefaultGraphAccess())));
    }

    @Test
    public void givenAGraphAccessThatDoesNotSupportAWrapper_whenCreatingLoadersForTheWrapper_thenNone() {
        // Given
        GraphAccess ownDatasetOnly = new DefaultGraphAccess() {
            private DatasetGraph own;

            @Override
            public boolean supports(DatasetGraph dsg) {
                if (this.own == null) {
                    this.own = dsg;
                }
                return dsg == this.own;
            }
        };
        DatasetGraph dsg = ring(3, ownDatasetOnly);
        Assert.assertNotNull(GraphAccessLoaders.forDataset(dsg));
        DatasetGraph wrapper = new DatasetGraphWrapper(dsg);

        // When and Then
        // The wrapper shares the dataset's context but might be hiding quads from its callers, so batching must not
        // reach past it to an access that has not said it supports it
        Assert.assertSame(wrapper.getContext().get(GraphAccess.SYMBOL), ownDatasetOnly);
        Assert.assertNull(GraphAccessLoaders.forDataset(wrapper));
    }

    @Test
    public void givenLoaders_whenCountingForManyNodes_thenEachCountIsAsGraphAccessGivesIt() {
        // Given
        DatasetGraph dsg = ring(3, new DefaultGraphAccess());
        GraphAccessLoaders loaders = GraphAccessLoaders.forDataset(dsg);
        Assert.assertSame(loaders.getDatasetGraph(), dsg);

        // When
        List<CompletableFuture<Long>> ends = new ArrayList<>();
        List<CompletableFuture<Long>> out = new ArrayList<>();
        List<CompletableFuture<Long>> in = new ArrayList<>();
        Txn.executeRead(dsg, () -> {
            for (int i = 0; i < 3; i++) {
                ends.add(loaders.countFollow(LINKS, node(i)));
                out.add(loaders.countRelationships(EdgeDirection.OUT, List.of(LINK, LINK), node(i)));
                in.add(loaders.countRelationships(EdgeDirection.IN, null, node(i)));
            }
            loaders.dispatchAll();
        });

        // Then
        for (int i = 0; i < 3; i++) {
            Assert.assertEquals(ends.get(i).join(), Long.valueOf(1));
            Assert.assertEquals(out.get(i).join(), Long.valueOf(1));
            Assert.assertEquals(in.get(i).join(), Long.valueOf(1));
        }
    }

    @Test(expectedExceptions = IllegalArgumentException.class,
          expectedExceptionsMessageRegExp = ".*per branch.*")
    public void givenAPathWithBranches_whenCountingThroughLoaders_thenIllegalArgument() {
        // Given
        GraphAccessLoaders loaders = GraphAccessLoaders.forDataset(ring(3, new DefaultGraphAccess()));
        Path branched = Path.of(Step.out(LINK)).branches(List.of(Step.out(LINK)), List.of(Step.in(LINK)));

        // When and Then
        loaders.countFollow(branched, node(0));
    }

    @Test
    public void givenARequestWithoutLoaders_whenAskingForThem_thenNone() {
        // Given
        GraphAccessLoaders loaders = GraphAccessLoaders.forDataset(ring(3, new DefaultGraphAccess()));
        DataFetchingEnvironment without = DataFetchingEnvironmentImpl.newDataFetchingEnvironment().build();
        DataFetchingEnvironment other =
                DataFetchingEnvironmentImpl.newDataFetchingEnvironment().dataLoaderRegistry(new DataLoaderRegistry())
                                           .build();
        DataFetchingEnvironment with =
                DataFetchingEnvironmentImpl.newDataFetchingEnvironment().dataLoaderRegistry(loaders).build();

        // When and Then
        Assert.assertNull(GraphAccessLoaders.of(without));
        Assert.assertNull(GraphAccessLoaders.of(other));
        Assert.assertSame(GraphAccessLoaders.of(with), loaders);
    }

    @Test
    public void givenBatchingTurnedOff_whenCreatingLoaders_thenNone() {
        String before = System.getProperty(GraphAccessLoaders.ENV_GRAPH_ACCESS_BATCHING);
        System.setProperty(GraphAccessLoaders.ENV_GRAPH_ACCESS_BATCHING, "false");
        try {
            Assert.assertNull(GraphAccessLoaders.forDataset(ring(3, new DefaultGraphAccess())));
        } finally {
            if (before == null) {
                System.clearProperty(GraphAccessLoaders.ENV_GRAPH_ACCESS_BATCHING);
            } else {
                System.setProperty(GraphAccessLoaders.ENV_GRAPH_ACCESS_BATCHING, before);
            }
        }
    }
}
