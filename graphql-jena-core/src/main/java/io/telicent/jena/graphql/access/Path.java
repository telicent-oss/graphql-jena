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

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * A fixed path for {@link GraphAccess#follow}: a trunk of steps from each start, then optionally two or more branches,
 * each a short chain of steps, read from every node the trunk reaches
 * <p>
 * Paths are plain graph questions: the fetcher that uses one supplies its predicates. Paths are immutable and equal
 * by value, so they can key a per-request cache or data loader.
 * </p>
 *
 * @param steps         The trunk, in order
 * @param branches      None, or two or more chains read from the trunk's last node (from the start if the trunk is
 *                      empty)
 * @param excludeStart  Whether to leave out an end that is its own start
 * @param withPredicate Whether each end carries the predicate of the triple that reached it
 * @param offset        Ends to skip per start, {@code 0} for none; must be {@code 0} with branches
 * @param limit         Most ends per start, {@code 0} for no limit; must be {@code 0} with branches
 */
public record Path(List<Step> steps, List<List<Step>> branches, boolean excludeStart, boolean withPredicate,
                   long offset, long limit) {

    /**
     * Creates a new path
     *
     * @param steps         The trunk, in order
     * @param branches      None, or two or more chains read from the trunk's last node
     * @param excludeStart  Whether to leave out an end that is its own start
     * @param withPredicate Whether each end carries the predicate of the triple that reached it
     * @param offset        Ends to skip per start
     * @param limit         Most ends per start, {@code 0} for no limit
     */
    public Path {
        Objects.requireNonNull(steps, "Steps cannot be null");
        Objects.requireNonNull(branches, "Branches cannot be null");
        steps = List.copyOf(steps);
        List<List<Step>> copied = new ArrayList<>(branches.size());
        for (List<Step> chain : branches) {
            if (chain.isEmpty()) {
                throw new IllegalArgumentException("A branch has at least one step");
            }
            copied.add(List.copyOf(chain));
        }
        branches = List.copyOf(copied);
        if (branches.size() == 1) {
            throw new IllegalArgumentException("A single branch is part of the trunk, give none or two or more");
        }
        if (steps.isEmpty() && branches.isEmpty()) {
            throw new IllegalArgumentException("A path has at least one step");
        }
        if (offset < 0 || limit < 0) {
            throw new IllegalArgumentException("Offset and limit cannot be negative");
        }
        if (!branches.isEmpty() && (offset != 0 || limit != 0)) {
            throw new IllegalArgumentException("Offset and limit cannot be used with branches");
        }
    }

    /**
     * A path of the given steps, every end, without predicates
     *
     * @param steps Steps
     * @return Path
     */
    public static Path of(Step... steps) {
        return new Path(List.of(steps), List.of(), false, false, 0, 0);
    }

    /**
     * This path with branches read from the end of its trunk
     *
     * @param branches Two or more chains of steps
     * @return Path
     */
    @SafeVarargs
    public final Path branches(List<Step>... branches) {
        return new Path(this.steps, List.of(branches), this.excludeStart, this.withPredicate, this.offset,
                        this.limit);
    }

    /**
     * This path, each end carrying the predicate of the triple that reached it
     *
     * @return Path
     */
    public Path withPredicates() {
        return new Path(this.steps, this.branches, this.excludeStart, true, this.offset, this.limit);
    }

    /**
     * This path, leaving out an end that is its own start
     *
     * @return Path
     */
    public Path excludingStart() {
        return new Path(this.steps, this.branches, true, this.withPredicate, this.offset, this.limit);
    }

    /**
     * This path, giving one page of the ends of each start
     *
     * @param offset Ends to skip
     * @param limit  Most ends, {@code 0} for no limit
     * @return Path
     */
    public Path page(long offset, long limit) {
        return new Path(this.steps, this.branches, this.excludeStart, this.withPredicate, offset, limit);
    }

    /**
     * The number of results per start that {@link GraphAccess#countFollow} gives: one per branch, or one
     *
     * @return Number of outputs
     */
    public int outputs() {
        return Math.max(1, this.branches.size());
    }
}
