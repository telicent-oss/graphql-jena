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
import io.telicent.jena.graphql.access.EndKind;
import io.telicent.jena.graphql.access.Path;
import io.telicent.jena.graphql.access.Step;
import io.telicent.jena.graphql.schemas.telicent.graph.models.TelicentGraphNode;
import io.telicent.jena.graphql.schemas.telicent.graph.models.inputs.Filter;
import org.apache.jena.graph.Node;
import org.apache.jena.sparql.core.DatasetGraph;
import org.apache.jena.sparql.core.Quad;
import org.apache.jena.vocabulary.RDF;

import java.util.List;
import java.util.stream.Stream;

/**
 * An abstract paging data fetcher that finds instances of types
 *
 * @param <TOutput> Output type
 */
@SuppressWarnings("java:S119")
public abstract class AbstractInstancesFetcher<TOutput>
        extends AbstractPagingFetcher<TelicentGraphNode, Node, TOutput> {
    private static final Node RDF_TYPE = RDF.type.asNode();

    /**
     * A class's instances as a path: {@code rdf:type} back from the class, to URIs and blank nodes
     */
    static final Path INSTANCES = Path.of(Step.in(RDF_TYPE).to(EndKind.NODE));

    /**
     * Creates a new instance fetcher with default paging settings.
     */
    protected AbstractInstancesFetcher() {
        super();
    }

    @Override
    protected Stream<Node> select(DataFetchingEnvironment environment, DatasetGraph dsg, TelicentGraphNode node, List<Filter> filters) {
        // NB - Filters not enabled for instances (wouldn't make sense anyway!)
        return dsg.stream(Node.ANY, Node.ANY, RDF_TYPE, node.getNode())
                  .filter(q -> q.getSubject().isURI() || q.getSubject().isBlank())
                  .map(Quad::getSubject)
                  .distinct();
    }
}
