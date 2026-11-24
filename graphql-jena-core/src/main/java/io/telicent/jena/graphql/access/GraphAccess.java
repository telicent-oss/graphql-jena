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
import org.apache.jena.sparql.core.DatasetGraph;
import org.apache.jena.sparql.core.Quad;
import org.apache.jena.sparql.util.Context;
import org.apache.jena.sparql.util.Symbol;

import java.util.Collection;
import java.util.List;
import java.util.stream.Stream;

/**
 * Optional, store-neutral access to common graph questions that a storage engine may be able to answer more cheaply
 * than by streaming quads through Jena's {@link DatasetGraph} API
 * <p>
 * A store that can answer these questions in its own engine places an implementation in the dataset's
 * {@link Context} under {@link #SYMBOL}. Fetchers look it up with {@link #get(DatasetGraph)} and, when that returns
 * {@code null}, fall back to streaming quads from the dataset exactly as they would without this interface.
 * </p>
 * <p>
 * <strong>An implementation is only ever used for a dataset it has said it supports.</strong> Dataset wrappers
 * usually share the context of the dataset they wrap, so a wrapper that filters what its callers may see, e.g. by
 * security labels, exposes the implementation of the store beneath it. A store that then answered from its own
 * storage would bypass that filtering. So {@link #get(DatasetGraph)} first asks the implementation whether it
 * {@link #supports(DatasetGraph)} the exact dataset the caller holds, and returns {@code null} unless it does, in
 * which case the caller streams quads through that dataset, wrappers and all, as it always has. An implementation
 * must refuse any dataset, or any wrapper around its own dataset, that it does not recognise.
 * </p>
 * <p>
 * Every method takes the dataset the caller is working with, inside the caller's transaction, and must answer
 * exactly as {@link DefaultGraphAccess} does over that dataset, i.e. as if by
 * {@link DatasetGraph#stream(Node, Node, Node, Node)} over every graph, so that any access control or visibility
 * applied by the dataset applies equally to answers given by an implementation.
 * </p>
 * <p>
 * The questions are plain graph questions with no knowledge of any GraphQL schema or ontology. Further questions may
 * be added in future versions.
 * </p>
 */
public interface GraphAccess {

    /**
     * Context symbol under which a dataset's {@link GraphAccess} implementation, if any, is held
     */
    Symbol SYMBOL = Symbol.create("graphql:graphAccess");

    /**
     * Gets whether this implementation can answer for the given dataset exactly as the dataset itself would
     * <p>
     * This is the safeguard against bypassing access control. An implementation must return {@code true} only if,
     * for this exact dataset object, its answers honour everything the dataset applies to
     * {@link DatasetGraph#stream(Node, Node, Node, Node)}. In particular, where the dataset is a wrapper around the
     * implementation's own dataset, the implementation must recognise every layer of wrapping and either know that
     * the layer passes quads through unchanged or apply the same filtering itself. It must return {@code false} for
     * any dataset or wrapper it does not recognise, since such a wrapper may hide quads from its callers.
     * </p>
     * <p>
     * There is deliberately no default: every implementation has to decide this for itself.
     * </p>
     *
     * @param dsg Dataset graph the caller is working with
     * @return True if this implementation may be used for the dataset, false if the caller must use the
     * {@link DatasetGraph} API directly
     */
    boolean supports(DatasetGraph dsg);

    /**
     * Counts the relationships of each of the given nodes
     * <p>
     * A relationship is a distinct {@code (subject, predicate, object)} triple, in any graph of the dataset (default or
     * named), counted once however many graphs contain it, that goes from the node ({@link EdgeDirection#OUT}, the
     * node is the subject) or to the node ({@link EdgeDirection#IN}, the node is the object) and whose other end is a
     * URI or a blank node.
     * </p>
     *
     * @param dsg        Dataset graph, in the caller's transaction
     * @param nodes      Nodes to count relationships for
     * @param direction  Direction of the relationships
     * @param predicates Predicates to count relationships for, {@code null} or empty to count relationships with any
     *                   predicate
     * @return One count per node, in the same order as {@code nodes}
     */
    long[] countRelationships(DatasetGraph dsg, List<Node> nodes, EdgeDirection direction,
                              Collection<Node> predicates);

    /**
     * Counts the relationships of a single node
     * <p>
     * A convenience for callers with one node, by default this asks
     * {@link #countRelationships(DatasetGraph, List, EdgeDirection, Collection)} about a list of that one node, so an
     * implementation need only provide that method.  It has its own name, rather than overloading, so that a call
     * passing {@code null} is never ambiguous.
     * </p>
     *
     * @param dsg        Dataset graph, in the caller's transaction
     * @param node       Node to count relationships for
     * @param direction  Direction of the relationships
     * @param predicates Predicates to count relationships for, {@code null} or empty to count relationships with any
     *                   predicate
     * @return Count of the node's relationships
     */
    default long countNodeRelationships(DatasetGraph dsg, Node node, EdgeDirection direction,
                                        Collection<Node> predicates) {
        return countRelationships(dsg, List.of(node), direction, predicates)[0];
    }

    /**
     * Gets a page of the relationships of a node, as counted by
     * {@link #countRelationships(DatasetGraph, List, EdgeDirection, Collection)}
     * <p>
     * Each distinct triple is returned once, as a quad whose graph carries no meaning. Relationships are returned in
     * an order that is stable for the same arguments while the dataset is unchanged, so consecutive pages neither
     * repeat nor miss relationships.  The order need not be the order in which the dataset streams its quads.
     * </p>
     * <p>
     * The returned stream may hold resources of the store, so the caller must close it, e.g. with
     * try-with-resources, as consuming a stream does not close it.
     * </p>
     *
     * @param dsg        Dataset graph, in the caller's transaction
     * @param node       Node
     * @param direction  Direction of the relationships
     * @param predicates Predicates to return relationships for, {@code null} or empty for relationships with any
     *                   predicate
     * @param offset     Number of relationships to skip, {@code 0} to start from the first relationship
     * @param limit      Maximum number of relationships to return
     * @return Stream of relationships, which the caller must close
     * @throws IllegalArgumentException Thrown if {@code offset} or {@code limit} is negative
     */
    Stream<Quad> relationships(DatasetGraph dsg, Node node, EdgeDirection direction, Collection<Node> predicates,
                               long offset, long limit);

    /**
     * Follows a fixed path from each of the given nodes
     * <p>
     * Each step goes from the nodes reached so far across every triple, in any graph of the dataset, whose predicate is
     * one of the step's predicates (any predicate if it has none), from subject to object ({@link EdgeDirection#OUT})
     * or object to subject ({@link EdgeDirection#IN}), keeping the other end if it is of the step's {@link EndKind}.
     * The answer for a start is the set of distinct ends of the last step: an end reached by several routes, or
     * through the same triple in several graphs, is given once (with {@link Path#withPredicate()}, once per
     * predicate).  With branches, every node the trunk reaches is followed down each branch, and its ends carry a
     * group number shared by the ends read from the same trunk node.
     * </p>
     * <p>
     * Ends come in an order that is stable for the same arguments while the dataset is unchanged, so pages made with
     * {@link Path#page(long, long)} neither repeat nor miss ends.  The default answers hop by hop through
     * {@link DatasetGraph#stream(Node, Node, Node, Node)}, which defines the expected answers for any other
     * implementation.
     * </p>
     *
     * @param dsg    Dataset graph, in the caller's transaction
     * @param starts Nodes to start from
     * @param path   Path to follow
     * @return For each start, in the same order as {@code starts}, the ends reached; empty if none
     */
    default List<List<End>> follow(DatasetGraph dsg, List<Node> starts, Path path) {
        return DefaultGraphAccess.followByStream(dsg, starts, path);
    }

    /**
     * Counts the distinct ends that {@link #follow(DatasetGraph, List, Path)} gives each start, ignoring the path's
     * offset and limit
     *
     * @param dsg    Dataset graph, in the caller's transaction
     * @param starts Nodes to start from
     * @param path   Path to follow
     * @return Counts: for start {@code i} and branch {@code b}, at {@code i * path.outputs() + b}
     */
    default long[] countFollow(DatasetGraph dsg, List<Node> starts, Path path) {
        return DefaultGraphAccess.countByStream(dsg, starts, path);
    }

    /**
     * Gets the {@link GraphAccess} implementation to use for a dataset, if one has been placed in its context and
     * it {@link #supports(DatasetGraph)} this dataset
     * <p>
     * A context is commonly shared between a dataset and the wrappers around it, so finding an implementation in the
     * context does not by itself mean it may be used for this dataset, see {@link #supports(DatasetGraph)}.
     * </p>
     *
     * @param dsg Dataset graph the caller is working with
     * @return Graph access implementation, or {@code null} if the dataset has none, or has one that does not support
     * this dataset, and callers should use the {@link DatasetGraph} API directly
     */
    static GraphAccess get(DatasetGraph dsg) {
        if (dsg == null) {
            return null;
        }
        Context context = dsg.getContext();
        if (context == null) {
            return null;
        }
        return context.get(SYMBOL) instanceof GraphAccess access && access.supports(dsg) ? access : null;
    }
}
