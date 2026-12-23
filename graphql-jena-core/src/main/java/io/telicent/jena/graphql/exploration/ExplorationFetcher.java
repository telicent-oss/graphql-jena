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

import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import org.apache.jena.graph.Node;
import org.apache.jena.sparql.core.DatasetGraph;

import java.util.*;
import java.util.function.Function;

/** GraphQL adapter for the reusable bounded traversal service. */
public final class ExplorationFetcher implements DataFetcher<Map<String, Object>> {
    private final Function<DataFetchingEnvironment, DatasetGraph> dataset;

    /**
     * Creates an adapter for either the core or Telicent execution context.
     * @param dataset resolves the exact authorised dataset from the execution context
     */
    public ExplorationFetcher(Function<DataFetchingEnvironment, DatasetGraph> dataset) {
        this.dataset = Objects.requireNonNull(dataset);
    }

    @Override
    public Map<String, Object> get(DataFetchingEnvironment environment) {
        String field = environment.getField().getName();
        boolean neighbourhood = "neighbourhood".equals(field);
        List<String> predicates = environment.getArgument("predicates");
        String graph = environment.getArgument("graph");
        GraphExploration.Options options = new GraphExploration.Options(
                environment.getArgument(neighbourhood ? "depth" : "maxHops"),
                GraphExploration.Direction.valueOf(environment.getArgument("direction")),
                predicates.stream().map(GraphExploration::iri).toList(),
                graph == null ? null : GraphExploration.iri(graph), environment.getArgument("maxNodes"),
                environment.getArgument("maxEdges"), environment.getArgument("maxExaminedEdges"),
                environment.getArgument("timeoutMs"));
        DatasetGraph dsg = this.dataset.apply(environment);
        if (neighbourhood) {
            return result(GraphExploration.neighbourhood(dsg, GraphExploration.iri(environment.getArgument("node")),
                                                         options));
        }
        Node from = GraphExploration.iri(environment.getArgument("from"));
        Node to = GraphExploration.iri(environment.getArgument("to"));
        if ("allPaths".equals(field)) {
            GraphExploration.PathsResult result =
                    GraphExploration.allPaths(dsg, from, to, options, environment.getArgument("maxPaths"),
                                              environment.getArgument("shortestOnly"));
            Map<String, Object> output = new LinkedHashMap<>();
            output.put("status", result.status().name());
            output.put("limitReason", result.limitReason());
            output.put("examinedEdges", result.examinedEdges());
            output.put("paths", result.paths().stream().map(ExplorationFetcher::path).toList());
            return output;
        }
        return result(GraphExploration.shortestPath(dsg, from, to, options));
    }

    private static Map<String, Object> result(GraphExploration.Result result) {
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("status", result.status().name());
        output.put("limitReason", result.limitReason());
        output.put("examinedEdges", result.examinedEdges());
        output.put("length", result.status() == GraphExploration.Status.FOUND ? result.edges().size() : null);
        output.put("nodes", result.nodes().stream().map(ExplorationFetcher::term).toList());
        output.put("edges", result.edges().stream().map(ExplorationFetcher::edge).toList());
        return output;
    }

    private static Map<String, Object> path(GraphExploration.Path path) {
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("length", path.length());
        output.put("nodes", path.nodes().stream().map(ExplorationFetcher::term).toList());
        output.put("edges", path.edges().stream().map(ExplorationFetcher::edge).toList());
        return output;
    }

    private static Map<String, Object> term(Node node) {
        return Map.of("kind", node.isBlank() ? "BLANK" : "URI", "value",
                      node.isBlank() ? node.getBlankNodeLabel() : node.getURI());
    }

    private static Map<String, Object> edge(GraphExploration.Edge edge) {
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("subject", term(edge.quad().getSubject()));
        output.put("predicate", edge.quad().getPredicate().getURI());
        output.put("object", term(edge.quad().getObject()));
        String graph = null;
        if (!edge.quad().isDefaultGraph()) {
            Node graphNode = edge.quad().getGraph();
            graph = graphNode.isURI() ? graphNode.getURI() : "_:" + graphNode.getBlankNodeLabel();
        }
        output.put("graph", graph);
        output.put("direction", edge.direction().name());
        return output;
    }
}
