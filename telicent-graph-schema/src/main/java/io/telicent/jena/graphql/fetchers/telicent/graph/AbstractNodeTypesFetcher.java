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
import io.telicent.jena.graphql.access.End;
import io.telicent.jena.graphql.access.EndKind;
import io.telicent.jena.graphql.access.GraphAccessLoaders;
import io.telicent.jena.graphql.access.Path;
import io.telicent.jena.graphql.access.Step;
import io.telicent.jena.graphql.schemas.telicent.graph.models.TelicentGraphNode;
import io.telicent.jena.graphql.schemas.telicent.graph.models.inputs.Filter;
import org.apache.jena.graph.Node;
import org.apache.jena.sparql.core.DatasetGraph;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

/**
 * Abstract data fetcher that finds the declared {@code rdf:type}'s for a node
 *
 * @param <TOutput> Output type
 */
@SuppressWarnings("java:S119")
public abstract class AbstractNodeTypesFetcher<TOutput>
        extends AbstractPagingFetcher<TelicentGraphNode, Node, TOutput> {

    /**
     * Default constructor
     */
    protected AbstractNodeTypesFetcher() {
        super();
    }

    @Override
    protected Stream<Node> select(DataFetchingEnvironment environment, DatasetGraph dsg, TelicentGraphNode node,
                                  List<Filter> filters) {
        // NB - Filters not enabled for node types
        return getNodeTypes(environment, dsg, node).stream();
    }

    /**
     * Gets the declared types for a node, reusing request-scoped cached values where available
     *
     * @param environment Data fetching environment
     * @param dsg         Dataset graph
     * @param node        Node
     * @return Declared types
     */
    @SuppressWarnings("java:S2259")
    protected List<Node> getNodeTypes(DataFetchingEnvironment environment, DatasetGraph dsg, TelicentGraphNode node) {
        return NodeTypes.get(environment, node.getNode(), () -> loadNodeTypes(dsg, node));
    }

    /**
     * Loads the declared types for a node from the dataset
     *
     * @param dsg  Dataset graph
     * @param node Node
     * @return Declared types
     */
    protected List<Node> loadNodeTypes(DatasetGraph dsg, TelicentGraphNode node) {
        return NodeTypes.load(dsg, node.getNode());
    }

    /**
     * A node's declared types as a path: {@code rdf:type} from the node, to URIs and blank nodes
     */
    static final Path TYPES = Path.of(Step.out(org.apache.jena.vocabulary.RDF.type.asNode()).to(EndKind.NODE));

    @Override
    protected CompletableFuture<TOutput> batched(DataFetchingEnvironment environment, GraphAccessLoaders loaders,
                                                 DatasetGraph dsg, TelicentGraphNode node, List<Filter> filters) {
        return loaders.follow(TYPES, node.getNode())
                      .thenApply(ends -> map(environment, dsg, node,
                                             applyLimitAndOffset(environment, ends.stream().map(End::node))));
    }
}
