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

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * One step of a {@link Path}: from a node across one triple whose predicate is one of {@code predicates} (any
 * predicate if empty), {@link EdgeDirection#OUT} from subject to object or {@link EdgeDirection#IN} from object to
 * subject, to a term of the given kind
 *
 * @param predicates Predicates the step may take, empty for any
 * @param direction  Direction of the step
 * @param kind       Kind of term the step may end at
 */
public record Step(List<Node> predicates, EdgeDirection direction, EndKind kind) {

    /**
     * Creates a new step
     *
     * @param predicates Predicates the step may take, empty for any
     * @param direction  Direction of the step
     * @param kind       Kind of term the step may end at
     */
    public Step {
        Objects.requireNonNull(predicates, "Predicates cannot be null, use an empty list for any predicate");
        Objects.requireNonNull(direction, "Direction cannot be null");
        Objects.requireNonNull(kind, "Kind cannot be null");
        predicates = List.copyOf(predicates);
        for (Node p : predicates) {
            if (!p.isConcrete()) {
                throw new IllegalArgumentException("Predicates must be concrete, use an empty list for any predicate");
            }
        }
    }

    /**
     * A step from subject to object, to any term
     *
     * @param predicates Predicates, none for any
     * @return Step
     */
    public static Step out(Node... predicates) {
        return new Step(Arrays.asList(predicates), EdgeDirection.OUT, EndKind.ANY);
    }

    /**
     * A step from object to subject, to any term
     *
     * @param predicates Predicates, none for any
     * @return Step
     */
    public static Step in(Node... predicates) {
        return new Step(Arrays.asList(predicates), EdgeDirection.IN, EndKind.ANY);
    }

    /**
     * This step, ending only at terms of the given kind
     *
     * @param kind Kind
     * @return Step
     */
    public Step to(EndKind kind) {
        return new Step(this.predicates, this.direction, kind);
    }
}
