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
import org.apache.jena.sparql.core.Quad;
import org.apache.jena.sparql.core.DatasetGraph;
import org.apache.jena.sparql.core.DatasetGraphFactory;
import org.apache.jena.sparql.core.DatasetGraphWrapper;
import org.apache.jena.sparql.util.Context;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.List;

public class TestGraphAccessLookup {

    @Test
    public void givenNullDataset_whenLookingUp_thenNone() {
        // Given, When and Then
        Assert.assertNull(GraphAccess.get(null));
    }

    @Test
    public void givenInMemoryDataset_whenLookingUp_thenNone() {
        // Given
        DatasetGraph dsg = DatasetGraphFactory.createTxnMem();

        // When and Then
        Assert.assertNull(GraphAccess.get(dsg));
    }

    @Test
    public void givenDatasetWithAccessInContext_whenLookingUp_thenFound() {
        // Given
        DatasetGraph dsg = DatasetGraphFactory.createTxnMem();
        GraphAccess access = new DefaultGraphAccess();
        dsg.getContext().set(GraphAccess.SYMBOL, access);

        // When and Then
        Assert.assertSame(GraphAccess.get(dsg), access);
    }

    @Test
    public void givenWrappedDataset_whenLookingUp_thenFoundThroughTheWrapper() {
        // Given
        DatasetGraph dsg = DatasetGraphFactory.createTxnMem();
        GraphAccess access = new DefaultGraphAccess();
        dsg.getContext().set(GraphAccess.SYMBOL, access);
        DatasetGraph wrapper = new DatasetGraphWrapper(dsg);

        // When and Then
        Assert.assertSame(GraphAccess.get(wrapper), access);
    }

    /**
     * A graph access that supports only the one dataset it was created for, as a store reading its own storage would
     */
    private static final class OwnDatasetOnlyAccess extends DefaultGraphAccess {
        private final DatasetGraph own;

        private OwnDatasetOnlyAccess(DatasetGraph own) {
            this.own = own;
        }

        @Override
        public boolean supports(DatasetGraph dsg) {
            return dsg == this.own;
        }
    }

    @Test
    public void givenAccessThatSupportsOnlyItsOwnDataset_whenLookingUpThroughAWrapper_thenNone() {
        // Given
        DatasetGraph dsg = DatasetGraphFactory.createTxnMem();
        GraphAccess access = new OwnDatasetOnlyAccess(dsg);
        dsg.getContext().set(GraphAccess.SYMBOL, access);
        DatasetGraph wrapper = new DatasetGraphWrapper(dsg);

        // When and Then
        // The wrapper shares the dataset's context, so the access is there to be found, but it must not be used for a
        // dataset it has not said it supports as that wrapper might be hiding quads from its callers
        Assert.assertSame(wrapper.getContext().get(GraphAccess.SYMBOL), access);
        Assert.assertNull(GraphAccess.get(wrapper));
        Assert.assertSame(GraphAccess.get(dsg), access);
    }

    @Test
    public void givenDefaultAccess_whenAskedWhetherItSupportsAnyDataset_thenItDoes() {
        // Given
        DatasetGraph dsg = DatasetGraphFactory.createTxnMem();

        // When and Then
        Assert.assertTrue(new DefaultGraphAccess().supports(dsg));
        Assert.assertTrue(new DefaultGraphAccess().supports(new DatasetGraphWrapper(dsg)));
    }

    @Test
    public void givenOneNode_whenCounting_thenSameAsCountingAListOfThatNode() {
        // Given
        DatasetGraph dsg = DatasetGraphFactory.createTxnMem();
        Node a = AbstractGraphAccessTests.uri("a");
        Node p = AbstractGraphAccessTests.uri("p");
        dsg.add(Quad.defaultGraphIRI, a, p, AbstractGraphAccessTests.uri("b"));
        dsg.add(AbstractGraphAccessTests.uri("g"), a, p, AbstractGraphAccessTests.uri("b"));
        dsg.add(AbstractGraphAccessTests.uri("g"), a, p, AbstractGraphAccessTests.uri("c"));
        GraphAccess access = new DefaultGraphAccess();

        // When and Then
        Assert.assertEquals(access.countNodeRelationships(dsg, a, EdgeDirection.OUT, null), 2L);
        Assert.assertEquals(access.countNodeRelationships(dsg, a, EdgeDirection.OUT, null),
                            access.countRelationships(dsg, List.of(a), EdgeDirection.OUT, null)[0]);
        Assert.assertEquals(access.countNodeRelationships(dsg, a, EdgeDirection.IN, null), 0L);
    }

    @Test
    public void givenSymbolWithOtherValue_whenLookingUp_thenNone() {
        // Given
        DatasetGraph dsg = DatasetGraphFactory.createTxnMem();
        dsg.getContext().set(GraphAccess.SYMBOL, "not a graph access");

        // When and Then
        Assert.assertNull(GraphAccess.get(dsg));
    }

    @Test
    public void givenDatasetWithNoContext_whenLookingUp_thenNone() {
        // Given
        DatasetGraph dsg = new DatasetGraphWrapper(DatasetGraphFactory.createTxnMem()) {
            @Override
            public Context getContext() {
                return null;
            }
        };

        // When and Then
        Assert.assertNull(GraphAccess.get(dsg));
    }

    @Test(expectedExceptions = NullPointerException.class)
    public void givenNoDirection_whenCounting_thenRejected() {
        // Given
        DatasetGraph dsg = DatasetGraphFactory.createTxnMem();

        // When and Then
        new DefaultGraphAccess().countRelationships(dsg, List.of(AbstractGraphAccessTests.uri("a")), null, null);
    }

    @Test(expectedExceptions = NullPointerException.class)
    public void givenNoNodes_whenCounting_thenRejected() {
        // Given
        DatasetGraph dsg = DatasetGraphFactory.createTxnMem();

        // When and Then
        new DefaultGraphAccess().countRelationships(dsg, null, EdgeDirection.OUT, null);
    }
}
