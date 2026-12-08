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
package io.telicent.jena.graphql.execution;

import graphql.ExecutionResult;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.TypeDefinitionRegistry;
import org.apache.jena.sparql.core.DatasetGraph;
import org.apache.jena.sparql.core.DatasetGraphFactory;
import org.dataloader.BatchLoader;
import org.dataloader.DataLoader;
import org.dataloader.DataLoaderFactory;
import org.dataloader.DataLoaderRegistry;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Verifies that a {@link DataLoader} whose batch function completes at once runs on the calling thread, inside the
 * read transaction that {@link AbstractDatasetExecutor} opens, and that it batches a field across every node of a
 * level into one call
 */
public class TestDataLoaderExecution {

    /** One call of the batch function: its thread, whether the dataset was in a transaction, and its keys */
    private record Batch(String thread, boolean inTransaction, List<Integer> keys) {
    }

    /**
     * An executor whose items have a value and children, both loaded through data loaders, recording each batch
     */
    private static final class BatchingExecutor extends AbstractDatasetExecutor {
        private final List<Batch> batches = new ArrayList<>();
        private final boolean batching;

        BatchingExecutor(DatasetGraph dsg, boolean batching) throws IOException {
            super(dsg);
            this.batching = batching;
        }

        @Override
        protected TypeDefinitionRegistry loadRawSchema() {
            return new SchemaParser().parse("""
                    type Query { items(n: Int): [Item] }
                    type Item { id: Int  value: String  children: [Item] }
                    """);
        }

        private BatchLoader<Integer, Object> recording(java.util.function.Function<Integer, Object> f) {
            return keys -> {
                batches.add(new Batch(Thread.currentThread().getName(), dsg.isInTransaction(), List.copyOf(keys)));
                return CompletableFuture.completedFuture(keys.stream().map(f).toList());
            };
        }

        @Override
        protected DataLoaderRegistry createDataLoaderRegistry(DatasetGraph dsg) {
            if (!batching) {
                return null;
            }
            DataLoaderRegistry registry = new DataLoaderRegistry();
            registry.register("values", DataLoaderFactory.newDataLoader(recording(k -> "v" + k)));
            registry.register("children",
                              DataLoaderFactory.newDataLoader(recording(k -> List.of(10 * k + 1, 10 * k + 2))));
            return registry;
        }

        @Override
        protected RuntimeWiring.Builder buildRuntimeWiring() {
            return RuntimeWiring.newRuntimeWiring()
                                .type("Query", t -> t.dataFetcher("items", env -> {
                                    List<Integer> items = new ArrayList<>();
                                    for (int i = 1; i <= (Integer) env.getArgument("n"); i++) {
                                        items.add(i);
                                    }
                                    return items;
                                }))
                                .type("Item", t -> t.dataFetcher("id", env -> env.getSource())
                                                    .dataFetcher("value", env -> {
                                                        DataLoader<Integer, Object> l = env.getDataLoader("values");
                                                        return l.load(env.getSource());
                                                    })
                                                    .dataFetcher("children", env -> {
                                                        DataLoader<Integer, Object> l = env.getDataLoader("children");
                                                        return l.load(env.getSource());
                                                    }));
        }

        @Override
        protected boolean extendsCoreSchema() {
            return false;
        }
    }

    @Test
    public void givenBatchingDataLoaders_whenExecuted_thenEachLevelIsOneBatchOnCallingThreadInsideTransaction()
            throws IOException {
        // Given
        BatchingExecutor executor = new BatchingExecutor(DatasetGraphFactory.createTxnMem(), true);

        // When
        ExecutionResult result = executor.execute("{ items(n: 5) { id value children { id value children { id } } } }");

        // Then
        Assert.assertTrue(result.getErrors().isEmpty(), "Unexpected errors: " + result.getErrors());
        Map<String, Object> data = result.getData();
        List<?> items = (List<?>) data.get("items");
        Assert.assertEquals(items.size(), 5);
        Assert.assertEquals(((Map<?, ?>) items.get(0)).get("value"), "v1");
        Assert.assertEquals(((List<?>) ((Map<?, ?>) items.get(0)).get("children")).size(), 2);
        Assert.assertFalse(executor.batches.isEmpty());
        for (Batch b : executor.batches) {
            Assert.assertEquals(b.thread(), Thread.currentThread().getName(), "batch " + b.keys());
            Assert.assertTrue(b.inTransaction(), "batch " + b.keys());
        }
        // Level one: values and children of 5 items; level two: values and children of 10. At most one batch per
        // loader per level (graphql-java may dispatch a level's values with the next level's), never one per load
        Assert.assertTrue(executor.batches.size() <= 4, "batches: " + executor.batches);
        Assert.assertEquals(executor.batches.stream().mapToInt(b -> b.keys().size()).sum(), 30);
    }

    @Test
    public void givenNoRegistry_whenExecuted_thenNoDataLoaderIsUsed() throws IOException {
        // Given
        BatchingExecutor executor = new BatchingExecutor(DatasetGraphFactory.createTxnMem(), false);

        // When
        ExecutionResult result = executor.execute("{ items(n: 2) { id } }");

        // Then
        Assert.assertTrue(result.getErrors().isEmpty(), "Unexpected errors: " + result.getErrors());
        Assert.assertTrue(executor.batches.isEmpty());
    }
}
