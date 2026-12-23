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

import org.apache.jena.graph.Node;
import org.apache.jena.graph.NodeFactory;
import org.apache.jena.query.QueryBuildException;
import org.apache.jena.query.QueryExecException;
import org.apache.jena.sparql.core.Quad;
import org.apache.jena.sparql.core.Var;
import org.apache.jena.sparql.engine.ExecutionContext;
import org.apache.jena.sparql.engine.QueryIterator;
import org.apache.jena.sparql.engine.binding.Binding;
import org.apache.jena.sparql.engine.binding.BindingBuilder;
import org.apache.jena.sparql.engine.binding.BindingFactory;
import org.apache.jena.sparql.engine.iterator.QueryIterPlainWrapper;
import org.apache.jena.sparql.expr.NodeValue;
import org.apache.jena.sparql.pfunction.PropFuncArg;
import org.apache.jena.sparql.pfunction.PropFuncArgType;
import org.apache.jena.sparql.pfunction.PropertyFunctionEval;
import org.apache.jena.sparql.pfunction.PropertyFunctionRegistry;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/**
 * SPARQL property functions over {@link GraphExploration}, searching the query's own dataset. In an ABAC-secured
 * deployment that is the requesting user's filtered view, so paths only use statements the user may see.
 * <p>
 * Inputs are the subject list, outputs the object list. Trailing inputs and outputs may be omitted. Outputs may be
 * variables or constants (which then filter the rows). There is one row per path node, or per neighbourhood edge.
 * The syntax below shows the original columns; every output list also accepts trailing status and limit reason:
 * </p>
 * <pre>
 * (from to [maxHops [direction [predicate ...]]]) path:shortest (?length ?index ?node ?predicate ?graph ?direction)
 * (from to [maxHops [maxPaths [direction [predicate ...]]]]) path:all (?path ?length ?index ?node ?predicate ?graph ?direction)
 * (from to [maxHops [maxPaths [direction [predicate ...]]]]) path:allShortest (... as path:all)
 * (node [depth [direction [predicate ...]]]) path:neighbourhood (?subject ?predicate ?object ?graph ?direction)
 * </pre>
 * <p>
 * {@code ?index} counts nodes from 0 at the start. {@code ?predicate}, {@code ?graph} and {@code ?direction} describe
 * the statement followed into the node, so are unbound at index 0; {@code ?graph} is also unbound for the default
 * graph. Append {@code ?status ?limitReason} to any full output list to receive the search outcome and partial
 * results. Empty results produce one status-only row in this mode. Without a status output, any exhausted budget
 * raises a query error. Append {@code path:graph <graphIRI>} after direction to restrict the named graph; other
 * trailing IRIs remain predicate filters.
 * </p>
 */
public final class PathPropertyFunctions {
    private PathPropertyFunctions() {}

    /** Namespace of the path property functions, conventionally given the {@code path:} prefix. */
    public static final String NS = "http://telicent.io/path#";
    /** One shortest path. */
    public static final String SHORTEST = NS + "shortest";
    /** Simple paths, shortest first. */
    public static final String ALL = NS + "all";
    /** Every path of the shortest length. */
    public static final String ALL_SHORTEST = NS + "allShortest";
    /** The statements around a node. */
    public static final String NEIGHBOURHOOD = NS + "neighbourhood";

    // SPARQL callers cannot pass the budgets, so they get the largest GraphExploration allows
    static final int MAX_NODES = 5000;
    static final int MAX_EDGES = 10000;
    static final int MAX_EXAMINED_EDGES = 100000;
    static final int TIMEOUT_MS = 5000;

    private static final AtomicBoolean REGISTERED = new AtomicBoolean();

    /** Registers the functions in the global property function registry, once. */
    public static void register() {
        if (!REGISTERED.getAndSet(true)) {
            register(PropertyFunctionRegistry.get());
        }
    }

    /**
     * Registers the functions in a registry.
     * @param registry registry
     */
    public static void register(PropertyFunctionRegistry registry) {
        registry.put(SHORTEST, uri -> new Paths(Kind.SHORTEST));
        registry.put(ALL, uri -> new Paths(Kind.ALL));
        registry.put(ALL_SHORTEST, uri -> new Paths(Kind.ALL_SHORTEST));
        registry.put(NEIGHBOURHOOD, uri -> new Neighbourhood());
    }

    private enum Kind { SHORTEST, ALL, ALL_SHORTEST }

    /** Common argument handling. */
    private abstract static class Base extends PropertyFunctionEval {
        private final String name;
        private final int minInputs;
        private final int maxOutputs;

        Base(String name, int minInputs, int maxOutputs) {
            super(PropFuncArgType.PF_ARG_LIST, PropFuncArgType.PF_ARG_LIST);
            this.name = name;
            this.minInputs = minInputs;
            this.maxOutputs = maxOutputs;
        }

        @Override
        public void build(PropFuncArg argSubject, Node predicate, PropFuncArg argObject, ExecutionContext execCxt) {
            super.build(argSubject, predicate, argObject, execCxt);
            if (argSubject.getArgListSize() < this.minInputs) {
                throw new QueryBuildException(this.name + " needs at least " + this.minInputs + " subject arguments");
            }
            if (argObject.getArgListSize() < 1 || argObject.getArgListSize() > this.maxOutputs) {
                throw new QueryBuildException(this.name + " takes 1 to " + this.maxOutputs + " object arguments");
            }
        }

        RuntimeException error(String message) {
            return new QueryExecException(this.name + ": " + message);
        }

        Node resource(List<Node> args, int index, String what) {
            Node node = args.get(index);
            if (!(node.isURI() || node.isBlank())) {
                throw error(what + " must be a bound IRI or blank node");
            }
            return node;
        }

        int integer(List<Node> args, int index, String what, int fallback) {
            if (args.size() <= index) {
                return fallback;
            }
            Node node = args.get(index);
            if (node.isLiteral()) {
                NodeValue value = NodeValue.makeNode(node);
                if (value.isInteger()) {
                    try {
                        return value.getInteger().intValueExact();
                    } catch (ArithmeticException e) {
                        throw error(what + " is out of range");
                    }
                }
            }
            throw error(what + " must be an integer");
        }

        GraphExploration.Direction direction(List<Node> args, int index, GraphExploration.Direction fallback) {
            if (args.size() <= index) {
                return fallback;
            }
            Node node = args.get(index);
            try {
                if (node.isLiteral()) {
                    return GraphExploration.Direction.valueOf(node.getLiteralLexicalForm().toUpperCase(Locale.ROOT));
                }
            } catch (IllegalArgumentException e) {
                // Fall through to the error below
            }
            throw error("direction must be \"OUT\", \"IN\" or \"BOTH\"");
        }

        GraphExploration.Options options(List<Node> args, int predicatesFrom, int hops,
                                         GraphExploration.Direction direction) {
            List<Node> predicates = new ArrayList<>();
            Node graph = null;
            Iterator<Node> filters = args.subList(Math.min(predicatesFrom, args.size()), args.size()).iterator();
            while (filters.hasNext()) {
                Node arg = filters.next();
                if (arg.equals(NodeFactory.createURI(NS + "graph"))) {
                    graph = graphFilter(filters, graph);
                } else {
                    predicates.add(arg);
                }
            }
            try {
                return new GraphExploration.Options(hops, direction, predicates, graph, MAX_NODES, MAX_EDGES,
                                                    MAX_EXAMINED_EDGES, TIMEOUT_MS);
            } catch (IllegalArgumentException e) {
                throw error(e.getMessage());
            }
        }

        private Node graphFilter(Iterator<Node> filters, Node graph) {
            if (graph != null || !filters.hasNext()) {
                throw error("path:graph must be followed by one named graph IRI and occur only once");
            }
            Node value = filters.next();
            if (!value.isURI()) {
                throw error("path:graph must be followed by one named graph IRI and occur only once");
            }
            return value;
        }

        void checkStatus(List<Node> outputs, int dataColumns, GraphExploration.Status status, String reason) {
            if (status == GraphExploration.Status.LIMIT_REACHED && outputs.size() <= dataColumns) {
                throw error("search stopped (" + reason + "); request the status and limitReason outputs for partial results");
            }
        }

        static Node[] withStatus(Node[] values, GraphExploration.Status status, String reason) {
            Node[] row = Arrays.copyOf(values, values.length + 2);
            row[values.length] = NodeFactory.createLiteralString(status.name());
            row[values.length + 1] = reason == null ? null : NodeFactory.createLiteralString(reason);
            return row;
        }

        static void emptyResult(List<Binding> rows, Binding binding, List<Node> out, int dataColumns,
                                GraphExploration.Status status, String reason) {
            if (out.size() > dataColumns) {
                rows.add(bind(binding, out, withStatus(new Node[dataColumns], status, reason)));
            }
        }

        /** Binds one output row; constants in the object list filter rows. Null values leave variables unbound. */
        static Binding bind(Binding parent, List<Node> outputs, Node... values) {
            BindingBuilder builder = BindingFactory.builder(parent);
            for (int i = 0; i < outputs.size(); i++) {
                Node target = outputs.get(i);
                Node value = values[i];
                if (target.isVariable()) {
                    Var variable = Var.alloc(target);
                    if (builder.contains(variable)) {
                        if (!Objects.equals(builder.get(variable), value)) {
                            return null;
                        }
                    } else if (value != null) {
                        builder.add(variable, value);
                    }
                } else if (!target.equals(value)) {
                    return null;
                }
            }
            return builder.build();
        }

        static QueryIterator rows(List<Binding> rows, ExecutionContext execCxt) {
            return QueryIterPlainWrapper.create(rows.stream().filter(Objects::nonNull).iterator(), execCxt);
        }

        static BooleanSupplier cancelled(ExecutionContext execCxt) {
            AtomicBoolean signal = execCxt.getCancelSignal();
            return signal == null ? () -> false : signal::get;
        }
    }

    private static Node graph(GraphExploration.Edge edge) {
        return edge == null || edge.quad().isDefaultGraph() ? null : edge.quad().getGraph();
    }

    private static Node directionNode(GraphExploration.Edge edge) {
        return edge == null ? null : NodeFactory.createLiteralString(edge.direction().name());
    }

    /** path:shortest, path:all and path:allShortest. */
    private static final class Paths extends Base {
        private final Kind kind;

        private static Node intNode(int value) {
            return NodeValue.makeInteger(value).asNode();
        }

        private static Node predicate(GraphExploration.Edge edge) {
            return edge == null ? null : edge.quad().getPredicate();
        }

        Paths(Kind kind) {
            super(switch (kind) {
                case SHORTEST -> "path:shortest";
                case ALL -> "path:all";
                case ALL_SHORTEST -> "path:allShortest";
            }, 2, kind == Kind.SHORTEST ? 8 : 9);
            this.kind = kind;
        }

        @Override
        public QueryIterator execEvaluated(Binding binding, PropFuncArg argSubject, Node predicate,
                                           PropFuncArg argObject, ExecutionContext execCxt) {
            List<Node> in = argSubject.getArgList();
            Node from = resource(in, 0, "from");
            Node to = resource(in, 1, "to");
            boolean shortest = this.kind == Kind.SHORTEST;
            int hops = integer(in, 2, "maxHops", shortest ? 6 : 4);
            int maxPaths = shortest ? 1 : integer(in, 3, "maxPaths", 10);
            int next = shortest ? 3 : 4;
            GraphExploration.Options options =
                    options(in, next + 1, hops, direction(in, next, GraphExploration.Direction.OUT));
            GraphExploration.PathsResult result = search(execCxt, from, to, options, maxPaths);
            List<Node> out = argObject.getArgList();
            int dataColumns = shortest ? 6 : 7;
            checkStatus(out, dataColumns, result.status(), result.limitReason());
            List<Binding> rows = new ArrayList<>();
            if (result.paths().isEmpty()) {
                emptyResult(rows, binding, out, dataColumns, result.status(), result.limitReason());
            }
            for (int p = 0; p < result.paths().size(); p++) {
                addPathRows(rows, binding, out, result, p, shortest);
            }
            return rows(rows, execCxt);
        }

        private GraphExploration.PathsResult search(ExecutionContext execCxt, Node from, Node to,
                                                    GraphExploration.Options options, int maxPaths) {
            if (this.kind == Kind.SHORTEST) {
                GraphExploration.Result result = GraphExploration.shortestPath(execCxt.getDataset(), from, to, options,
                                                                               cancelled(execCxt));
                List<GraphExploration.Path> paths = result.status() == GraphExploration.Status.FOUND ?
                        List.of(new GraphExploration.Path(result.nodes(), result.edges())) : List.of();
                return new GraphExploration.PathsResult(result.status(), paths, result.limitReason(), result.examinedEdges());
            }
            if (maxPaths < 1 || maxPaths > GraphExploration.MAX_PATHS) {
                throw error("maxPaths must be between 1 and " + GraphExploration.MAX_PATHS);
            }
            return GraphExploration.allPaths(execCxt.getDataset(), from, to, options, maxPaths,
                                             this.kind == Kind.ALL_SHORTEST, cancelled(execCxt));
        }

        private static void addPathRows(List<Binding> rows, Binding binding, List<Node> out,
                                        GraphExploration.PathsResult result, int pathIndex, boolean shortest) {
            GraphExploration.Path path = result.paths().get(pathIndex);
            for (int i = 0; i < path.nodes().size(); i++) {
                GraphExploration.Edge edge = i == 0 ? null : path.edges().get(i - 1);
                Node[] row = { intNode(path.length()), intNode(i), path.nodes().get(i), predicate(edge),
                               graph(edge), directionNode(edge) };
                if (!shortest) {
                    row = prependPathIndex(row, pathIndex);
                }
                rows.add(bind(binding, out, withStatus(row, result.status(), result.limitReason())));
            }
        }

        private static Node[] prependPathIndex(Node[] row, int pathIndex) {
            Node[] withPath = new Node[row.length + 1];
            withPath[0] = intNode(pathIndex);
            System.arraycopy(row, 0, withPath, 1, row.length);
            return withPath;
        }
    }

    /** path:neighbourhood. */
    private static final class Neighbourhood extends Base {
        Neighbourhood() {
            super("path:neighbourhood", 1, 7);
        }

        @Override
        public QueryIterator execEvaluated(Binding binding, PropFuncArg argSubject, Node predicate,
                                           PropFuncArg argObject, ExecutionContext execCxt) {
            List<Node> in = argSubject.getArgList();
            Node node = resource(in, 0, "node");
            GraphExploration.Options options = options(in, 3, integer(in, 1, "depth", 1),
                                                       direction(in, 2, GraphExploration.Direction.BOTH));
            GraphExploration.Result result = GraphExploration.neighbourhood(execCxt.getDataset(), node, options,
                                                                            cancelled(execCxt));
            List<Node> out = argObject.getArgList();
            checkStatus(out, 5, result.status(), result.limitReason());
            List<Binding> rows = new ArrayList<>();
            if (result.edges().isEmpty()) {
                emptyResult(rows, binding, out, 5, result.status(), result.limitReason());
            }
            for (GraphExploration.Edge edge : result.edges()) {
                Quad quad = edge.quad();
                rows.add(bind(binding, out, withStatus(new Node[] { quad.getSubject(), quad.getPredicate(),
                        quad.getObject(), graph(edge), directionNode(edge) }, result.status(), result.limitReason())));
            }
            return rows(rows, execCxt);
        }
    }
}
