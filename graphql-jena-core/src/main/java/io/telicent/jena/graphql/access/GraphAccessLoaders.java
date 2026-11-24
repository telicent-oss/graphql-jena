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

import graphql.schema.DataFetchingEnvironment;
import io.telicent.jena.graphql.schemas.models.EdgeDirection;
import org.apache.jena.graph.Node;
import org.apache.jena.sparql.core.DatasetGraph;
import org.dataloader.BatchLoader;
import org.dataloader.DataLoader;
import org.dataloader.DataLoaderFactory;
import org.dataloader.DataLoaderRegistry;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * A request's data loaders over a dataset's {@link GraphAccess}: the same question asked of many nodes while a level of
 * the query is fetched is answered by one call
 * <p>
 * Created per request by an executor whose dataset has a {@link GraphAccess} (see {@link #forDataset(DatasetGraph)}),
 * and handed to graphql-java as the request's {@link DataLoaderRegistry}, through which fetchers find it again
 * ({@link #of(DataFetchingEnvironment)}).  A dataset with no {@link GraphAccess} gets none, so its fetchers run as they
 * always have.  One loader is made for each distinct question on first use, keyed by value, so it needs no knowledge
 * of any schema.  Its batch functions complete at once, on the calling thread, inside the request's read transaction.
 * </p>
 */
public class GraphAccessLoaders extends DataLoaderRegistry {

    private final DatasetGraph dsg;
    private final GraphAccess access;
    private final Map<Object, String> names = new HashMap<>();

    /**
     * Creates the loaders for one request
     *
     * @param dsg    Dataset graph the request runs over
     * @param access Its graph access
     */
    public GraphAccessLoaders(DatasetGraph dsg, GraphAccess access) {
        this.dsg = Objects.requireNonNull(dsg, "Dataset cannot be null");
        this.access = Objects.requireNonNull(access, "Graph access cannot be null");
    }

    /**
     * System property that turns batching off when set to {@code false}: fields are then fetched one node at a time,
     * still through the dataset's {@link GraphAccess} where a fetcher uses it.  Batching is on by default.
     */
    public static final String BATCHING = "graphql.jena.graphAccess.batching";

    /**
     * Creates the loaders for a request over the given dataset, if it has a {@link GraphAccess} and batching is on
     *
     * @param dsg Dataset graph
     * @return Loaders, or {@code null} if the dataset has no graph access or batching is off
     */
    public static GraphAccessLoaders forDataset(DatasetGraph dsg) {
        if ("false".equalsIgnoreCase(System.getProperty(BATCHING))) {
            return null;
        }
        GraphAccess access = GraphAccess.get(dsg);
        return access == null ? null : new GraphAccessLoaders(dsg, access);
    }

    /**
     * Gets the loaders of the request a fetcher is running in, if it has any
     *
     * @param environment Data fetching environment
     * @return Loaders, or {@code null} if the request has none and the fetcher should work as it does without them
     */
    public static GraphAccessLoaders of(DataFetchingEnvironment environment) {
        return environment.getDataLoaderRegistry() instanceof GraphAccessLoaders loaders ? loaders : null;
    }

    /**
     * Gets the dataset graph these loaders read
     *
     * @return Dataset graph
     */
    public DatasetGraph getDatasetGraph() {
        return this.dsg;
    }

    /**
     * Loads the ends of a path from a node, batched with every other node loaded for the same path at this level of the
     * query
     *
     * @param path  Path
     * @param start Start node
     * @return Future ends, as {@link GraphAccess#follow(DatasetGraph, List, Path)} gives them for this node
     */
    public CompletableFuture<List<End>> follow(Path path, Node start) {
        DataLoader<Node, List<End>> loader = loader(new FollowKey(path), () -> starts -> CompletableFuture.completedFuture(
                this.access.follow(this.dsg, starts, path)));
        return loader.load(start);
    }

    /**
     * Loads the number of ends of a path from a node, batched like {@link #follow(Path, Node)}
     *
     * @param path  Path, with no branches
     * @param start Start node
     * @return Future count
     */
    public CompletableFuture<Long> countFollow(Path path, Node start) {
        if (!path.branches().isEmpty()) {
            throw new IllegalArgumentException("Counts of a path with branches are per branch, use GraphAccess directly");
        }
        DataLoader<Node, Long> loader = loader(new CountKey(path), () -> starts -> {
            long[] counts = this.access.countFollow(this.dsg, starts, path);
            List<Long> out = new ArrayList<>(counts.length);
            for (long c : counts) {
                out.add(c);
            }
            return CompletableFuture.completedFuture(out);
        });
        return loader.load(start);
    }

    /**
     * Loads the number of relationships of a node, batched with every other node counted for the same direction and
     * predicates at this level of the query
     *
     * @param direction  Direction
     * @param predicates Predicates, {@code null} or empty for any
     * @param node       Node
     * @return Future count, as
     * {@link GraphAccess#countRelationships(DatasetGraph, List, EdgeDirection, Collection)} gives it
     */
    public CompletableFuture<Long> countRelationships(EdgeDirection direction, Collection<Node> predicates, Node node) {
        List<Node> ps = predicates == null ? List.of() : List.copyOf(new LinkedHashSet<>(predicates));
        DataLoader<Node, Long> loader = loader(new RelationshipCountKey(direction, ps), () -> nodes -> {
            long[] counts = this.access.countRelationships(this.dsg, nodes, direction, ps);
            List<Long> out = new ArrayList<>(counts.length);
            for (long c : counts) {
                out.add(c);
            }
            return CompletableFuture.completedFuture(out);
        });
        return loader.load(node);
    }

    private record FollowKey(Path path) {
    }

    private record CountKey(Path path) {
    }

    private record RelationshipCountKey(EdgeDirection direction, List<Node> predicates) {
    }

    @SuppressWarnings({ "unchecked", "rawtypes" })
    private synchronized <V> DataLoader<Node, V> loader(Object key,
                                                        java.util.function.Supplier<BatchLoader<Node, V>> batch) {
        String name = this.names.computeIfAbsent(key, k -> "graph-access-" + this.names.size());
        DataLoader existing = this.getDataLoader(name);
        if (existing != null) {
            return existing;
        }
        // The registry may hold an instrumented copy of what it is given: load through the one it holds, or the load
        // is never dispatched
        this.register(name, DataLoaderFactory.newDataLoader(batch.get()));
        return this.getDataLoader(name);
    }
}
