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

import org.apache.jena.atlas.iterator.Iter;
import org.apache.jena.graph.Node;
import org.apache.jena.graph.NodeFactory;
import org.apache.jena.sparql.core.DatasetGraph;
import org.apache.jena.sparql.core.Quad;
import org.apache.jena.system.Txn;

import java.net.URI;
import java.util.*;
import java.util.function.BooleanSupplier;

/**
 * Bounded breadth-first exploration of the exact dataset supplied by the caller. Never unwraps a dataset or uses a
 * storage shortcut: security and distribution filters therefore apply to every examined statement.
 */
public final class GraphExploration {
    private GraphExploration() {}

    /** Traversal direction relative to the current node. */
    public enum Direction {
        /** Follow subject to object. */
        OUT,
        /** Follow object to subject. */
        IN,
        /** Follow either direction. */
        BOTH
    }

    /** Search outcome; NOT_FOUND means no path within the requested hop bound, not global disconnection. */
    public enum Status {
        /** A path with the fewest permitted hops was found. */
        FOUND,
        /** No path was found within the requested traversal bounds. */
        NOT_FOUND,
        /** Neighbourhood expansion completed within the requested depth. */
        COMPLETE,
        /** A resource budget or cancellation prevented completion. */
        LIMIT_REACHED
    }

    /**
     * Resource limits, enforced for each operation. Predicates and graph restrict which statements may be traversed.
     * @param hops maximum hops (0–10)
     * @param direction edge direction
     * @param predicates permitted predicate IRIs; empty means all
     * @param graph named graph IRI; null means all graphs
     * @param maxNodes maximum discovered nodes (1–5000)
     * @param maxEdges maximum retained discovery edges (1–10000); neighbourhoods return these edges
     * @param maxExaminedEdges maximum statements examined (1–100000), including literal-valued statements
     * @param timeoutMs cooperative time limit (1–5000 milliseconds)
     */
    public record Options(int hops, Direction direction, List<Node> predicates, Node graph, int maxNodes,
                          int maxEdges, int maxExaminedEdges, int timeoutMs) {
        /** Validates bounds and copies the predicate filters. */
        public Options {
            bound("hops", hops, 0, 10);
            bound("maxNodes", maxNodes, 1, 5000);
            bound("maxEdges", maxEdges, 1, 10000);
            bound("maxExaminedEdges", maxExaminedEdges, 1, 100000);
            bound("timeoutMs", timeoutMs, 1, 5000);
            Objects.requireNonNull(direction, "direction");
            predicates = List.copyOf(predicates);
            if (predicates.size() > 100 || predicates.stream().anyMatch(p -> !p.isURI())) {
                throw new IllegalArgumentException("predicates must contain at most 100 IRIs");
            }
            if (graph != null && !graph.isURI()) {
                throw new IllegalArgumentException("graph must be an IRI");
            }
        }
    }

    /**
     * A traversed RDF statement, retaining graph identity and traversal direction.
     * @param quad visible statement
     * @param direction direction followed through the statement
     */
    public record Edge(Quad quad, Direction direction) {}

    /**
     * Search result. Path nodes and edges are in traversal order. Neighbourhood nodes and edges are discovery ordered.
     * @param status outcome
     * @param nodes visible discovered nodes, or ordered path nodes
     * @param edges visible statements
     * @param limitReason exhausted budget, or null
     * @param examinedEdges number of statements examined
     */
    public record Result(Status status, List<Node> nodes, List<Edge> edges, String limitReason, int examinedEdges) {
        /** Copies result collections so later callers cannot mutate the answer. */
        public Result {
            nodes = List.copyOf(nodes);
            edges = List.copyOf(edges);
        }
    }

    /**
     * One path, ordered from the requested start to the target.
     * @param nodes path nodes, including both endpoints
     * @param edges traversed statements; one fewer than the nodes
     */
    public record Path(List<Node> nodes, List<Edge> edges) {
        /** Copies the path so later callers cannot mutate it. */
        public Path {
            nodes = List.copyOf(nodes);
            edges = List.copyOf(edges);
        }

        /**
         * Gets the number of hops.
         * @return hop count
         */
        public int length() {
            return this.edges.size();
        }
    }

    /**
     * Result of a multiple-path search. Paths are ordered by length, then by store order.
     * @param status outcome; {@code LIMIT_REACHED} can carry the paths found before the limit
     * @param paths paths found
     * @param limitReason exhausted budget, or null
     * @param examinedEdges number of statements examined
     */
    public record PathsResult(Status status, List<Path> paths, String limitReason, int examinedEdges) {
        /** Copies the paths so later callers cannot mutate the answer. */
        public PathsResult {
            paths = List.copyOf(paths);
        }
    }

    /** Largest number of paths one {@link #allPaths} call may return. */
    public static final int MAX_PATHS = 1000;

    /**
     * Expands a resource through at most the requested number of hops. Literal values are not traversal vertices.
     * @param dataset caller's authorised dataset
     * @param start starting resource
     * @param options limits and filters
     * @return bounded neighbourhood
     */
    public static Result neighbourhood(DatasetGraph dataset, Node start, Options options) {
        return neighbourhood(dataset, start, options, () -> false);
    }

    /**
     * As {@link #neighbourhood(DatasetGraph, Node, Options)}, also stopping when the caller cancels.
     * @param dataset caller's authorised dataset
     * @param start starting resource
     * @param options limits and filters
     * @param cancelled checked between storage calls, e.g. a SPARQL query's cancel signal
     * @return bounded neighbourhood
     */
    public static Result neighbourhood(DatasetGraph dataset, Node start, Options options, BooleanSupplier cancelled) {
        return search(dataset, start, null, options, cancelled);
    }

    /**
     * Finds one path with the fewest edges in the supplied dataset; equal-length ties follow store iteration order.
     * @param dataset caller's authorised dataset
     * @param start starting resource
     * @param target target resource
     * @param options limits and filters
     * @return path or an explicit unsuccessful outcome
     */
    public static Result shortestPath(DatasetGraph dataset, Node start, Node target, Options options) {
        return shortestPath(dataset, start, target, options, () -> false);
    }

    /**
     * As {@link #shortestPath(DatasetGraph, Node, Node, Options)}, also stopping when the caller cancels.
     * @param dataset caller's authorised dataset
     * @param start starting resource
     * @param target target resource
     * @param options limits and filters
     * @param cancelled checked between storage calls, e.g. a SPARQL query's cancel signal
     * @return path or an explicit unsuccessful outcome
     */
    public static Result shortestPath(DatasetGraph dataset, Node start, Node target, Options options,
                                      BooleanSupplier cancelled) {
        resource(target);
        return search(dataset, start, target, options, cancelled);
    }

    /**
     * Finds simple paths (no repeated node) with at most {@code options.hops()} edges, shortest first. Statements
     * in different graphs, or with different predicates, give distinct paths. Only nodes that can still reach the
     * target within the hop bound are explored, so the search cost follows the number of paths, not the graph size.
     * <p>
     * {@code options.maxNodes()} and {@code options.maxEdges()} bound the nodes and statements held while working out
     * which nodes can reach the target. If more than {@code maxPaths} paths exist, the first {@code maxPaths} are
     * returned with {@code LIMIT_REACHED} and {@code MAX_PATHS}.
     * </p>
     * @param dataset caller's authorised dataset
     * @param start starting resource
     * @param target target resource
     * @param options limits and filters
     * @param maxPaths maximum paths returned (1–{@value #MAX_PATHS})
     * @param shortestOnly only paths of the shortest length found (as Cypher's {@code allShortestPaths})
     * @param cancelled checked between storage calls and while enumerating paths
     * @return paths or an explicit unsuccessful outcome
     */
    public static PathsResult allPaths(DatasetGraph dataset, Node start, Node target, Options options, int maxPaths,
                                       boolean shortestOnly, BooleanSupplier cancelled) {
        Objects.requireNonNull(dataset, "dataset");
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(cancelled, "cancelled");
        resource(start);
        resource(target);
        bound("maxPaths", maxPaths, 1, MAX_PATHS);
        return Txn.calculateRead(dataset, () -> new Search(dataset, options, cancelled)
                .allPaths(start, target, maxPaths, shortestOnly));
    }

    /**
     * As {@link #allPaths(DatasetGraph, Node, Node, Options, int, boolean, BooleanSupplier)}, without cancellation.
     * @param dataset caller's authorised dataset
     * @param start starting resource
     * @param target target resource
     * @param options limits and filters
     * @param maxPaths maximum paths returned (1–{@value #MAX_PATHS})
     * @param shortestOnly only paths of the shortest length found
     * @return paths or an explicit unsuccessful outcome
     */
    public static PathsResult allPaths(DatasetGraph dataset, Node start, Node target, Options options, int maxPaths,
                                       boolean shortestOnly) {
        return allPaths(dataset, start, target, options, maxPaths, shortestOnly, () -> false);
    }

    /**
     * Parses a required absolute IRI without interpolating it into a query.
     * @param value IRI
     * @return URI node
     */
    public static Node iri(String value) {
        if (value == null || value.isBlank() || !URI.create(value).isAbsolute()) {
            throw new IllegalArgumentException("Expected an absolute IRI");
        }
        return NodeFactory.createURI(value);
    }

    private static void resource(Node node) {
        if (node == null || !(node.isURI() || node.isBlank())) {
            throw new IllegalArgumentException("Traversal endpoints must be resources");
        }
    }

    private static void bound(String name, int value, int min, int max) {
        if (value < min || value > max) {
            throw new IllegalArgumentException(name + " must be between " + min + " and " + max);
        }
    }

    private record Visit(Node node, int depth) {}
    private record Parent(Node node, Edge edge) {}

    private static Result search(DatasetGraph dataset, Node start, Node target, Options options,
                                 BooleanSupplier cancelled) {
        Objects.requireNonNull(dataset, "dataset");
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(cancelled, "cancelled");
        resource(start);
        return Txn.calculateRead(dataset, () -> new Search(dataset, options, cancelled).run(start, target));
    }

    private static final class Search {
        private final DatasetGraph dataset;
        private final Options options;
        private final BooleanSupplier cancelled;
        private final long deadline;
        private final Map<Node, Parent> parents = new LinkedHashMap<>();
        private final Map<Quad, Edge> edges = new LinkedHashMap<>();
        private final Deque<Visit> queue = new ArrayDeque<>();
        private int examined;
        private String limit;

        private Search(DatasetGraph dataset, Options options, BooleanSupplier cancelled) {
            this.dataset = dataset;
            this.options = options;
            this.cancelled = cancelled;
            this.deadline = System.nanoTime() + options.timeoutMs() * 1_000_000L;
        }

        private boolean available() {
            if (this.limit != null) {
                return false;
            }
            if (Thread.currentThread().isInterrupted() || this.cancelled.getAsBoolean()) {
                this.limit = "CANCELLED";
            } else if (System.nanoTime() - this.deadline >= 0) {
                this.limit = "TIMEOUT";
            }
            return this.limit == null;
        }

        private Result run(Node start, Node target) {
            // Do not echo a supplied endpoint into results unless it occurs in a visible statement.
            if (!exists(start)) {
                return result(target == null ? Status.COMPLETE : Status.NOT_FOUND, List.of(), List.of());
            }
            this.parents.put(start, new Parent(null, null));
            this.queue.add(new Visit(start, 0));
            if (start.equals(target)) {
                return path(target);
            }
            while (!this.queue.isEmpty() && available()) {
                Visit visit = this.queue.remove();
                if (visit.depth() == this.options.hops()) {
                    continue;
                }
                Result found = expandVisit(visit, target);
                if (found != null) {
                    return found;
                }
            }

            return target == null ? result(Status.COMPLETE, new ArrayList<>(this.parents.keySet()),
                                            new ArrayList<>(this.edges.values())) :
                                    result(Status.NOT_FOUND, List.of(), List.of());
        }

        private Result expandVisit(Visit visit, Node target) {
            List<Node> predicates = this.options.predicates().isEmpty() ? List.of(Node.ANY) :
                                    this.options.predicates().stream().distinct().toList();
            for (Direction direction : directions()) {
                for (Node predicate : predicates) {
                    if (!available()) {
                        return null;
                    }
                    Result found = expand(visit, direction, predicate, target);
                    if (found != null) {
                        return found;
                    }
                }
            }
            return null;
        }

        private Node graph() {
            return this.options.graph() == null ? Node.ANY : this.options.graph();
        }

        private List<Direction> directions() {
            return this.options.direction() == Direction.BOTH ? List.of(Direction.OUT, Direction.IN) :
                   List.of(this.options.direction());
        }

        private boolean exists(Node node) {
            for (Direction direction : List.of(Direction.OUT, Direction.IN)) {
                if (!available()) {
                    return false;
                }
                Iterator<Quad> it = this.dataset.find(graph(), direction == Direction.OUT ? node : Node.ANY,
                                                     Node.ANY, direction == Direction.IN ? node : Node.ANY);
                try {
                    if (available() && it.hasNext()) {
                        return available();
                    }
                } finally {
                    Iter.close(it);
                }
            }
            return false;
        }

        private Result expand(Visit visit, Direction direction, Node predicate, Node target) {
            Iterator<Quad> it = this.dataset.find(graph(), direction == Direction.OUT ? visit.node() : Node.ANY,
                                                 predicate, direction == Direction.IN ? visit.node() : Node.ANY);
            try {
                while (available() && it.hasNext()) {
                    if (this.examined == this.options.maxExaminedEdges()) {
                        this.limit = "MAX_EXAMINED_EDGES";
                        return null;
                    }
                    Quad quad = it.next();
                    this.examined++;
                    if (!available()) {
                        return null;
                    }
                    Node next = direction == Direction.OUT ? quad.getObject() : quad.getSubject();
                    if (!(next.isURI() || next.isBlank())) {
                        continue;
                    }
                    Result found = discover(visit, quad, direction, next, target);
                    if (found != null) {
                        return found;
                    }
                }
            } finally {
                Iter.close(it);
            }
            return null;
        }

        private Result discover(Visit visit, Quad quad, Direction direction, Node next, Node target) {
            boolean discovered = this.parents.get(next) == null;
            if (discovered && this.parents.size() == this.options.maxNodes()) {
                this.limit = "MAX_NODES";
                return null;
            }
            if (!this.edges.containsKey(quad) && this.edges.size() == this.options.maxEdges()) {
                this.limit = "MAX_EDGES";
                return null;
            }
            Edge edge = new Edge(quad, direction);
            this.edges.computeIfAbsent(quad, key -> edge);
            this.parents.computeIfAbsent(next, key -> {
                this.queue.add(new Visit(key, visit.depth() + 1));
                return new Parent(visit.node(), edge);
            });
            if (discovered && next.equals(target)) {
                return path(target);
            }
            return null;
        }

        private Result path(Node target) {
            LinkedList<Node> nodes = new LinkedList<>();
            LinkedList<Edge> path = new LinkedList<>();
            Node node = target;
            while (node != null) {
                nodes.addFirst(node);
                Parent parent = this.parents.get(node);
                if (parent == null || parent.node() == null) {
                    break;
                }
                path.addFirst(parent.edge());
                node = parent.node();
            }
            return result(Status.FOUND, nodes, path);
        }

        // ---- All paths

        /** Shortest visible distance to the target, for each node found by the reverse search. */
        private final Map<Node, Integer> toTarget = new HashMap<>();
        /** Statements leading into those nodes, keyed by the node they leave, in the direction they are followed. */
        private final Map<Node, List<Edge>> forward = new HashMap<>();
        private int retained;

        private PathsResult allPaths(Node start, Node target, int maxPaths, boolean shortestOnly) {
            if (start.equals(target)) {
                // A simple path cannot leave and return, so the only path is the empty one, given visible evidence.
                return exists(start) ? paths(List.of(new Path(List.of(start), List.of())), Status.FOUND) :
                       paths(List.of(), Status.NOT_FOUND);
            }
            Integer shortest = reverseSearch(start, target, shortestOnly);
            if (shortest == null || this.limit != null) {
                return paths(List.of(), Status.NOT_FOUND);
            }
            List<Path> found = new ArrayList<>();
            int longest = shortestOnly ? shortest : this.options.hops();
            // One more than requested, so that MAX_PATHS is only reported when another path really exists
            for (int length = shortest; length <= longest && found.size() <= maxPaths && available(); length++) {
                LinkedHashSet<Node> onPath = new LinkedHashSet<>();
                onPath.add(start);
                enumerate(start, target, length, onPath, new ArrayList<>(), found, maxPaths + 1);
            }
            if (found.size() > maxPaths) {
                found = found.subList(0, maxPaths);
                if (this.limit == null) {
                    this.limit = "MAX_PATHS";
                }
            }
            return paths(found, found.isEmpty() ? Status.NOT_FOUND : Status.FOUND);
        }

        /**
         * Breadth-first search backwards from the target, recording each node's distance to it and the statements
         * leading towards it. Returns the start's distance, or null if the start cannot reach the target in bounds.
         */
        private Integer reverseSearch(Node start, Node target, boolean shortestOnly) {
            Deque<Visit> reverseQueue = new ArrayDeque<>();
            this.toTarget.put(target, 0);
            reverseQueue.add(new Visit(target, 0));
            while (!reverseQueue.isEmpty() && available()) {
                Visit visit = reverseQueue.remove();
                if (shouldReverseExpand(visit, start, shortestOnly)
                    && !reverseExpandVisit(visit, target, reverseQueue)) {
                    return null;
                }
            }
            return this.limit == null ? this.toTarget.get(start) : null;
        }

        private boolean shouldReverseExpand(Visit visit, Node start, boolean shortestOnly) {
            // Paths never pass back through the start; shortest-only searches stop at its distance.
            Integer startDistance = this.toTarget.get(start);
            return visit.depth() < this.options.hops() && !visit.node().equals(start)
                   && (!shortestOnly || startDistance == null || visit.depth() < startDistance);
        }

        private boolean reverseExpandVisit(Visit visit, Node target, Deque<Visit> reverseQueue) {
            for (Direction direction : directions()) {
                for (Node predicate : predicateFilters()) {
                    if (!reverseExpand(visit, direction, predicate, target, reverseQueue)) {
                        return false;
                    }
                }
            }
            return true;
        }

        /** Finds statements that a step in the given direction would follow into the visited node. */
        private boolean reverseExpand(Visit visit, Direction direction, Node predicate, Node target,
                                      Deque<Visit> reverseQueue) {
            Node node = visit.node();
            // Following OUT into node uses (x p node); following IN into node uses (node p x)
            Iterator<Quad> it = this.dataset.find(graph(), direction == Direction.IN ? node : Node.ANY, predicate,
                                                 direction == Direction.OUT ? node : Node.ANY);
            try {
                while (available() && it.hasNext()) {
                    if (this.examined == this.options.maxExaminedEdges()) {
                        this.limit = "MAX_EXAMINED_EDGES";
                        return false;
                    }
                    Quad quad = it.next();
                    this.examined++;
                    Node previous = direction == Direction.OUT ? quad.getSubject() : quad.getObject();
                    if (!(previous.isURI() || previous.isBlank()) || previous.equals(node) || previous.equals(target)) {
                        continue;
                    }
                    if (!retainReverseEdge(visit, previous, quad, direction, reverseQueue)) {
                        return false;
                    }
                }
            } finally {
                Iter.close(it);
            }
            return available();
        }

        private boolean retainReverseEdge(Visit visit, Node previous, Quad quad, Direction direction,
                                          Deque<Visit> reverseQueue) {
            if (!this.toTarget.containsKey(previous)) {
                if (this.toTarget.size() == this.options.maxNodes()) {
                    this.limit = "MAX_NODES";
                    return false;
                }
                this.toTarget.put(previous, visit.depth() + 1);
                reverseQueue.add(new Visit(previous, visit.depth() + 1));
            }
            if (this.retained == this.options.maxEdges()) {
                this.limit = "MAX_EDGES";
                return false;
            }
            this.retained++;
            this.forward.computeIfAbsent(previous, key -> new ArrayList<>()).add(new Edge(quad, direction));
            return true;
        }

        /** Depth-first enumeration of simple paths of exactly the remaining length, pruned by target distance. */
        private void enumerate(Node node, Node target, int remaining, LinkedHashSet<Node> onPath, List<Edge> path,
                               List<Path> found, int wanted) {
            if (remaining == 0) {
                if (node.equals(target)) {
                    found.add(new Path(new ArrayList<>(onPath), path));
                }
                return;
            }
            for (Edge edge : this.forward.getOrDefault(node, List.of())) {
                if (found.size() >= wanted || !available()) {
                    return;
                }
                Node next = edge.direction() == Direction.OUT ? edge.quad().getObject() : edge.quad().getSubject();
                Integer distance = this.toTarget.get(next);
                if (distance == null || distance > remaining - 1 || onPath.contains(next)) {
                    continue;
                }
                onPath.add(next);
                path.add(edge);
                enumerate(next, target, remaining - 1, onPath, path, found, wanted);
                path.removeLast();
                onPath.remove(next);
            }
        }

        private List<Node> predicateFilters() {
            return this.options.predicates().isEmpty() ? List.of(Node.ANY) :
                   this.options.predicates().stream().distinct().toList();
        }

        private PathsResult paths(List<Path> found, Status status) {
            return new PathsResult(this.limit == null ? status : Status.LIMIT_REACHED, found, this.limit,
                                   this.examined);
        }

        private Result result(Status status, List<Node> nodes, List<Edge> resultEdges) {
            return new Result(this.limit == null ? status : Status.LIMIT_REACHED, nodes, resultEdges,
                              this.limit, this.examined);
        }
    }
}
