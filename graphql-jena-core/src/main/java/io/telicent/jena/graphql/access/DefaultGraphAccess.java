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
     * Follows a path hop by hop through {@link DatasetGraph#stream(Node, Node, Node, Node)}: the expected answers of
     * {@link GraphAccess#follow(DatasetGraph, List, Path)}
     *
     * @param dsg    Dataset graph
     * @param starts Nodes to start from
     * @param path   Path
     * @return Ends per start
     */
    static List<List<End>> followByStream(DatasetGraph dsg, List<Node> starts, Path path) {
        Objects.requireNonNull(starts, "Starts cannot be null");
        Objects.requireNonNull(path, "Path cannot be null");
        List<List<End>> out = new ArrayList<>(starts.size());
        for (Node start : starts) {
            if (start == null || !start.isConcrete()) {
                throw new IllegalArgumentException("Starts must be concrete nodes");
            }
            if (path.branches().isEmpty() && path.limit() != 0) {
                out.add(followTrunkPage(dsg, start, path));
                continue;
            }
            Set<End> ends = path.branches().isEmpty() ? followTrunk(dsg, start, path) :
                            followBranches(dsg, start, path);
            long limit = path.limit() == 0 ? Long.MAX_VALUE : path.limit();
            out.add(ends.stream().skip(path.offset()).limit(limit).toList());
        }
        return out;
    }

    /**
     * One page of the ends of a path without branches, reading the last step only as far as the page needs: the
     * steps before it are taken whole, since any node they reach may lead to an end, then the last step's triples
     * are read in the same order as {@link #followTrunk(DatasetGraph, Node, Path)} reads them and reading stops once
     * the page is full. The ends are those of the whole list, skipped and limited, as they are in the same order.
     *
     * @param dsg   Dataset graph
     * @param start Start node
     * @param path  Path, with a limit
     * @return The page of ends
     */
    private static List<End> followTrunkPage(DatasetGraph dsg, Node start, Path path) {
        List<Step> steps = path.steps();
        Set<Node> nodes = new LinkedHashSet<>();
        if (steps.size() == 1) {
            nodes.add(start);
        } else {
            chain(dsg, steps.subList(0, steps.size() - 1), start).forEach(link -> nodes.add(link.end()));
        }
        Step last = steps.get(steps.size() - 1);
        List<Node> predicates = last.predicates().isEmpty() ? List.of(Node.ANY) : last.predicates();
        Page page = new Page(path.offset(), path.limit());
        for (Node node : nodes) {
            for (Node predicate : predicates) {
                if (fillPage(dsg, node, predicate, last, start, path, page)) {
                    return page.ends;
                }
            }
        }
        return page.ends;
    }

    /**
     * Reads one node's triples for one predicate of the last step into a page, stopping as soon as it is full
     *
     * @param dsg       Dataset graph
     * @param node      Node the last step starts from
     * @param predicate Predicate, or {@link Node#ANY}
     * @param last      Last step of the path
     * @param start     Start of the path
     * @param path      Path
     * @param page      Page being filled
     * @return Whether the page is full
     */
    private static boolean fillPage(DatasetGraph dsg, Node node, Node predicate, Step last, Node start, Path path,
                                    Page page) {
        try (Stream<Quad> quads = stream(dsg, node, predicate, last.direction())) {
            Iterator<Quad> it = quads.iterator();
            boolean full = false;
            while (!full && it.hasNext()) {
                End end = endOf(it.next(), last, start, path);
                full = end != null && page.offer(end);
            }
            return full;
        }
    }

    /**
     * The end a quad gives on the last step of a path, or {@code null} if it is of the wrong kind or is the start
     * when the path leaves the start out
     *
     * @param q     Quad read by the last step
     * @param last  Last step of the path
     * @param start Start of the path
     * @param path  Path
     * @return End, or {@code null}
     */
    private static End endOf(Quad q, Step last, Node start, Path path) {
        Node end = last.direction() == EdgeDirection.OUT ? q.getObject() : q.getSubject();
        if (!kindOk(last.kind(), end) || (path.excludeStart() && end.equals(start))) {
            return null;
        }
        return new End(end, path.withPredicate() ? q.getPredicate() : null, 0, 0);
    }

    /**
     * One page of distinct ends being filled: ends already seen are passed over, then the offset, then ends are kept
     * up to the limit
     */
    private static final class Page {
        private final Set<End> seen = new HashSet<>();
        private final List<End> ends = new ArrayList<>();
        private final long limit;
        private long toSkip;

        private Page(long offset, long limit) {
            this.toSkip = offset;
            this.limit = limit;
        }

        /**
         * Offers an end to the page
         *
         * @param end End
         * @return Whether the page is now full
         */
        private boolean offer(End end) {
            if (!this.seen.add(end)) {
                return false;
            }
            if (this.toSkip > 0) {
                this.toSkip--;
                return false;
            }
            this.ends.add(end);
            return this.ends.size() == this.limit;
        }
    }

    private static Set<End> followTrunk(DatasetGraph dsg, Node start, Path path) {
        Set<End> ends = new LinkedHashSet<>();
        for (Link link : chain(dsg, path.steps(), start)) {
            add(ends, path, start, link, 0, 0);
        }
        return ends;
    }

    private static Set<End> followBranches(DatasetGraph dsg, Node start, Path path) {
        Set<Node> trunkEnds = new LinkedHashSet<>();
        if (path.steps().isEmpty()) {
            trunkEnds.add(start);
        } else {
            chain(dsg, path.steps(), start).forEach(link -> trunkEnds.add(link.end()));
        }
        Set<End> ends = new LinkedHashSet<>();
        int group = 0;
        for (Node trunkEnd : trunkEnds) {
            for (int branch = 0; branch < path.branches().size(); branch++) {
                for (Link link : chain(dsg, path.branches().get(branch), trunkEnd)) {
                    add(ends, path, start, link, group, branch);
                }
            }
            group++;
        }
        return ends;
    }

    /**
     * Counts the ends of {@link #followByStream(DatasetGraph, List, Path)}, ignoring offset and limit
     *
     * @param dsg    Dataset graph
     * @param starts Nodes to start from
     * @param path   Path
     * @return Counts per start and branch
     */
    static long[] countByStream(DatasetGraph dsg, List<Node> starts, Path path) {
        Path all = new Path(path.steps(), path.branches(), path.excludeStart(), path.withPredicate(), 0, 0);
        List<List<End>> ends = followByStream(dsg, starts, all);
        long[] counts = new long[starts.size() * path.outputs()];
        for (int i = 0; i < ends.size(); i++) {
            for (End end : ends.get(i)) {
                counts[i * path.outputs() + end.branch()]++;
            }
        }
        return counts;
    }

    /**
     * A triple crossed by a step: its predicate and the node it reached
     *
     * @param predicate Predicate of the triple
     * @param end       Node the step reached
     */
    private record Link(Node predicate, Node end) {
    }

    private static void add(Set<End> ends, Path path, Node start, Link link, int group, int branch) {
        if (path.excludeStart() && link.end().equals(start)) {
            return;
        }
        ends.add(new End(link.end(), path.withPredicate() ? link.predicate() : null, group, branch));
    }

    /**
     * Takes each step in turn from the start node
     *
     * @param dsg   Dataset graph
     * @param steps Steps
     * @param start Start node
     * @return Links of the last step
     */
    private static Set<Link> chain(DatasetGraph dsg, List<Step> steps, Node start) {
        Set<Node> nodes = Set.of(start);
        Set<Link> links = Set.of();
        for (Step step : steps) {
            links = new LinkedHashSet<>();
            for (Node node : nodes) {
                links.addAll(step(dsg, step, node));
            }
            nodes = new LinkedHashSet<>();
            for (Link link : links) {
                nodes.add(link.end());
            }
        }
        return links;
    }

    private static Set<Link> step(DatasetGraph dsg, Step step, Node node) {
        Set<Link> links = new LinkedHashSet<>();
        List<Node> predicates = step.predicates().isEmpty() ? List.of(Node.ANY) : step.predicates();
        for (Node predicate : predicates) {
            try (Stream<Quad> quads = stream(dsg, node, predicate, step.direction())) {
                quads.forEach(q -> {
                    Node end = step.direction() == EdgeDirection.OUT ? q.getObject() : q.getSubject();
                    if (kindOk(step.kind(), end)) {
                        links.add(new Link(q.getPredicate(), end));
                    }
                });
            }
        }
        return links;
    }

    private static boolean kindOk(EndKind kind, Node n) {
        return switch (kind) {
            case ANY -> true;
            case NODE -> isNode(n);
            case LITERAL -> n.isLiteral();
        };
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
