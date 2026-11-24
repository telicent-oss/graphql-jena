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

import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import io.telicent.jena.graphql.access.GraphAccess;
import io.telicent.jena.graphql.access.GraphAccessLoaders;
import io.telicent.jena.graphql.schemas.models.EdgeDirection;
import io.telicent.jena.graphql.schemas.telicent.graph.models.NodePlaceholder;
import io.telicent.jena.graphql.schemas.telicent.graph.models.TelicentGraphNode;
import io.telicent.jena.graphql.schemas.telicent.graph.models.inputs.Filter;
import org.apache.jena.graph.Node;
import org.apache.jena.sparql.core.DatasetGraph;
import org.apache.jena.sparql.core.Quad;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

/**
 * A GraphQL {@link DataFetcher} that finds the counts of incoming/outgoing relationships for a node
 * <p>
 * If the dataset provides a {@link GraphAccess}, and the request's filters can be expressed as a
 * {@link GraphAccess#countRelationships(DatasetGraph, List, EdgeDirection, Collection)} call, then the count is
 * obtained from that. Otherwise the relationships are counted as they are streamed from the dataset, without building
 * and holding a list of them. In either case, if another field of the request has already built the list of these
 * relationships, then that list is counted.
 * </p>
 */
public class RelationshipCountsFetcher extends AbstractRelationshipsFetcher<Integer> {

    /**
     * Creates a new relationship counts fetcher
     * @param direction Direction of relationships to count
     */
    public RelationshipCountsFetcher(EdgeDirection direction) {
        super(direction);
    }

    @Override
    @SuppressWarnings("java:S2259")
    protected TelicentGraphNode getSource(DataFetchingEnvironment environment) {
        NodePlaceholder counts = environment.getSource();
        return counts.parent();
    }

    @Override
    protected Optional<Integer> fetchDirectly(DataFetchingEnvironment environment, DatasetGraph dsg,
                                              TelicentGraphNode node, List<Filter> filters) {
        if (isSelected(environment, node)) {
            // Another field of this request already built the list, so count that
            return Optional.empty();
        }
        GraphAccess access = GraphAccess.get(dsg);
        if (access != null) {
            Optional<Collection<Node>> predicates = graphAccessPredicates(filters);
            if (predicates.isPresent()) {
                return Optional.of(Math.toIntExact(
                        access.countNodeRelationships(dsg, node.getNode(), this.direction, predicates.get())));
            }
        }
        // Count as the relationships stream past, rather than building a list that would be held until the request
        // ends only to be counted
        try (Stream<Quad> relationships = streamRelationships(dsg, node, filters)) {
            return Optional.of(Math.toIntExact(relationships.count()));
        }
    }

    @Override
    protected Integer map(DataFetchingEnvironment environment, DatasetGraph dsg, TelicentGraphNode node,
                          Stream<Quad> input) {
        return Math.toIntExact(input.count());
    }

    @Override
    protected Stream<Quad> applyLimitAndOffset(DataFetchingEnvironment environment, Stream<Quad> stream) {
        // Want the full count so don't apply paging
        return stream;
    }

    @Override
    protected CompletableFuture<Integer> batched(DataFetchingEnvironment environment, GraphAccessLoaders loaders,
                                                 DatasetGraph dsg, TelicentGraphNode node, List<Filter> filters) {
        if (isSelected(environment, node)) {
            // Another field of this request already built the list, so count that as get() does
            return null;
        }
        Optional<Collection<Node>> predicates = graphAccessPredicates(filters);
        if (predicates.isEmpty()) {
            return null;
        }
        return loaders.countRelationships(this.direction, predicates.get(), node.getNode())
                      .thenApply(Math::toIntExact);
    }
}
