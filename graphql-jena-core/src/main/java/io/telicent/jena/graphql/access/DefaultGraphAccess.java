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

import io.telicent.jena.graphql.schemas.models.EdgeDirection;
import org.apache.jena.graph.Node;
import org.apache.jena.graph.Triple;
import org.apache.jena.sparql.core.DatasetGraph;
import org.apache.jena.sparql.core.Quad;

import java.util.*;
import java.util.stream.Stream;

/**
 * A {@link GraphAccess} implementation that answers every question by streaming quads from the dataset via
 * {@link DatasetGraph#stream(Node, Node, Node, Node)}
 * <p>
 * This defines the expected answers for any other implementation and is suitable for any dataset. It is never used
 * automatically: a dataset with no {@link GraphAccess} in its context is served by the fetchers' own code, which gives
 * the same answers.
 * </p>
 */
public class DefaultGraphAccess implements GraphAccess {

    /**
     * Creates a new default graph access
     */
    @SuppressWarnings("java:S1186")
    public DefaultGraphAccess() {

    }

    /**
     * {@inheritDoc}
     * <p>
     * The default implementation supports every dataset, since it only ever reads through the dataset it is given
     * and so sees exactly what that dataset lets its callers see.
     * </p>
     */
    @Override
    public boolean supports(DatasetGraph dsg) {
        return true;
    }

    @Override
    public long[] countRelationships(DatasetGraph dsg, List<Node> nodes, EdgeDirection direction,
                                     Collection<Node> predicates) {
        Objects.requireNonNull(nodes, "Nodes cannot be null");
        long[] counts = new long[nodes.size()];
        for (int i = 0; i < counts.length; i++) {
            try (Stream<Triple> triples = distinct(stream(dsg, nodes.get(i), direction, predicates))) {
                counts[i] = triples.count();
            }
        }
        return counts;
    }

    @Override
    public Stream<Quad> relationships(DatasetGraph dsg, Node node, EdgeDirection direction,
                                      Collection<Node> predicates, long offset, long limit) {
        if (offset < 0) {
            throw new IllegalArgumentException("offset cannot be negative");
        }
        if (limit < 0) {
            throw new IllegalArgumentException("limit cannot be negative");
        }
        return distinct(stream(dsg, node, direction, predicates)).skip(offset)
                                                                 .limit(limit)
                                                                 .map(t -> Quad.create(Quad.defaultGraphIRI, t));
    }

    /**
     * Streams the quads that represent relationships of a node, possibly including the same triple more than once
     *
     * @param dsg        Dataset graph
     * @param node       Node
     * @param direction  Direction of relationships
     * @param predicates Predicates, {@code null} or empty for any predicate
     * @return Stream of quads
     */
    protected Stream<Quad> stream(DatasetGraph dsg, Node node, EdgeDirection direction, Collection<Node> predicates) {
        Objects.requireNonNull(direction, "Direction cannot be null");
        Stream<Quad> quads = predicates == null || predicates.isEmpty() ? stream(dsg, node, Node.ANY, direction) :
                             predicates.stream().flatMap(p -> stream(dsg, node, p, direction));
        return switch (direction) {
            case OUT -> quads.filter(q -> isNode(q.getObject()));
            case IN -> quads.filter(q -> isNode(q.getSubject()));
        };
    }

    private static Stream<Quad> stream(DatasetGraph dsg, Node node, Node predicate, EdgeDirection direction) {
        return direction == EdgeDirection.OUT ? dsg.stream(Node.ANY, node, predicate, Node.ANY) :
               dsg.stream(Node.ANY, Node.ANY, predicate, node);
    }

    private static boolean isNode(Node n) {
        return n.isURI() || n.isBlank();
    }

    /**
     * Reduces quads to their distinct triples, in the order each triple is first seen
     *
     * @param quads Quads
     * @return Stream of distinct triples
     */
    private static Stream<Triple> distinct(Stream<Quad> quads) {
        return quads.map(Quad::asTriple).distinct();
    }
}
