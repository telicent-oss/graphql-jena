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

import org.apache.jena.graph.Node;
import org.apache.jena.graph.NodeFactory;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.List;

/**
 * Verifies that a {@link Path} or {@link Step} that could not be followed is refused when it is created
 */
public class TestPathValidation {

    private static final Node P = NodeFactory.createURI("https://example.org/p");
    private static final Node Q = NodeFactory.createURI("https://example.org/q");

    @Test(expectedExceptions = IllegalArgumentException.class,
          expectedExceptionsMessageRegExp = ".*at least one step.*")
    public void givenNoSteps_whenCreatingAPath_thenIllegalArgument() {
        Path.of();
    }

    @Test(expectedExceptions = IllegalArgumentException.class,
          expectedExceptionsMessageRegExp = ".*branch has at least one step.*")
    public void givenAnEmptyBranch_whenCreatingAPath_thenIllegalArgument() {
        Path.of(Step.out(P)).branches(List.of(Step.out(Q)), List.of());
    }

    @Test(expectedExceptions = IllegalArgumentException.class,
          expectedExceptionsMessageRegExp = ".*single branch.*")
    public void givenASingleBranch_whenCreatingAPath_thenIllegalArgument() {
        Path.of(Step.out(P)).branches(List.of(Step.out(Q)));
    }

    @Test(expectedExceptions = IllegalArgumentException.class,
          expectedExceptionsMessageRegExp = ".*cannot be negative.*")
    public void givenANegativeOffset_whenPagingAPath_thenIllegalArgument() {
        Path.of(Step.out(P)).page(-1, 10);
    }

    @Test(expectedExceptions = IllegalArgumentException.class,
          expectedExceptionsMessageRegExp = ".*cannot be negative.*")
    public void givenANegativeLimit_whenPagingAPath_thenIllegalArgument() {
        Path.of(Step.out(P)).page(0, -1);
    }

    @Test(expectedExceptions = IllegalArgumentException.class,
          expectedExceptionsMessageRegExp = ".*cannot be used with branches.*")
    public void givenBranches_whenPagingAPath_thenIllegalArgument() {
        Path.of(Step.out(P)).branches(List.of(Step.out(P)), List.of(Step.in(Q))).page(0, 10);
    }

    @Test(expectedExceptions = IllegalArgumentException.class,
          expectedExceptionsMessageRegExp = ".*must be concrete.*")
    public void givenAPredicateThatIsNotConcrete_whenCreatingAStep_thenIllegalArgument() {
        Step.out(Node.ANY);
    }

    @Test
    public void givenBranches_whenAskingForOutputs_thenOnePerBranch() {
        Assert.assertEquals(Path.of(Step.out(P)).outputs(), 1);
        Assert.assertEquals(Path.of(Step.out(P)).branches(List.of(Step.out(P)), List.of(Step.in(Q))).outputs(), 2);
    }
}
