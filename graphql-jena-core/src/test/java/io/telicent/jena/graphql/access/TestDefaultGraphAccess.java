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
import org.apache.jena.sparql.core.DatasetGraph;
import org.apache.jena.sparql.core.DatasetGraphFactory;
import org.apache.jena.sparql.core.DatasetGraphWrapper;
import org.apache.jena.sparql.core.Quad;
import org.apache.jena.system.Txn;
import org.apache.jena.vocabulary.RDF;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

public class TestDefaultGraphAccess extends AbstractGraphAccessTests {

    @Override
    protected DatasetGraph createDataset(Collection<Quad> quads) {
        DatasetGraph dsg = DatasetGraphFactory.createTxnMem();
        Txn.executeWrite(dsg, () -> quads.forEach(dsg::add));
        return dsg;
    }

    @Override
    protected GraphAccess createAccess(DatasetGraph dsg) {
        return new DefaultGraphAccess();
    }

    private static final Path INSTANCES = Path.of(Step.in(RDF.type.asNode()).to(EndKind.NODE));

    /**
     * A dataset that counts the quads its streams have handed out
     */
    private static final class CountingDataset extends DatasetGraphWrapper {
        private final AtomicLong read = new AtomicLong();

        private CountingDataset(DatasetGraph dsg) {
            super(dsg);
        }

        @Override
        public Stream<Quad> stream(Node g, Node s, Node p, Node o) {
            return super.stream(g, s, p, o).peek(q -> this.read.incrementAndGet());
        }

        private long readSince(long before) {
            return this.read.get() - before;
        }
    }

    /**
     * A class with the given number of instances, each typed in the default graph and again in a named graph, so each
     * instance is two quads but one end
     */
    private CountingDataset classWithInstances(Node type, int instances) {
        List<Quad> quads = new ArrayList<>();
        for (int i = 0; i < instances; i++) {
            Node instance = uri("instance" + i);
            quads.add(Quad.create(Quad.defaultGraphIRI, instance, RDF.type.asNode(), type));
            quads.add(Quad.create(uri("graph"), instance, RDF.type.asNode(), type));
        }
        return new CountingDataset(createDataset(quads));
    }

    private static List<End> follow(DatasetGraph dsg, Node start, Path path) {
        return Txn.calculateRead(dsg, () -> new DefaultGraphAccess().follow(dsg, List.of(start), path)).get(0);
    }

    @Test
    public void givenAClassWithManyInstances_whenFollowingTheFirstPage_thenOnlyThePageIsRead() {
        // Given
        Node type = uri("Type");
        CountingDataset dsg = classWithInstances(type, 1000);
        List<End> whole = follow(dsg, type, INSTANCES);
        long before = dsg.read.get();

        // When
        List<End> page = follow(dsg, type, INSTANCES.page(0, 10));

        // Then
        Assert.assertEquals(page, whole.subList(0, 10));
        Assert.assertTrue(dsg.readSince(before) <= 20,
                          "a page of 10 reads at most 20 quads (each instance twice), read " + dsg.readSince(before));
    }

    @Test
    public void givenAPageDeepIntoTheList_whenFollowing_thenReadingStopsAtTheEndOfThePage() {
        // Given
        Node type = uri("Type");
        CountingDataset dsg = classWithInstances(type, 1000);
        List<End> whole = follow(dsg, type, INSTANCES);
        long before = dsg.read.get();

        // When
        List<End> page = follow(dsg, type, INSTANCES.page(100, 10));

        // Then
        Assert.assertEquals(page, whole.subList(100, 110));
        Assert.assertTrue(dsg.readSince(before) <= 220,
                          "skipping 100 and taking 10 reads at most 220 quads, read " + dsg.readSince(before));
    }

    @Test
    public void givenTwoSteps_whenFollowingOnePage_thenTheFirstStepIsReadWholeAndTheLastOnlyAsFarAsThePage() {
        // Given: a hub linked to three classes of 300 instances each
        Node hub = uri("hub");
        Node link = uri("link");
        List<Quad> quads = new ArrayList<>();
        for (int c = 0; c < 3; c++) {
            Node type = uri("Type" + c);
            quads.add(Quad.create(Quad.defaultGraphIRI, hub, link, type));
            for (int i = 0; i < 300; i++) {
                quads.add(Quad.create(Quad.defaultGraphIRI, uri("instance" + c + "-" + i), RDF.type.asNode(), type));
            }
        }
        CountingDataset dsg = new CountingDataset(createDataset(quads));
        Path path = Path.of(Step.out(link).to(EndKind.NODE), Step.in(RDF.type.asNode()).to(EndKind.NODE));
        List<End> whole = follow(dsg, hub, path);
        long before = dsg.read.get();

        // When
        List<End> page = follow(dsg, hub, path.page(0, 5));

        // Then
        Assert.assertEquals(whole.size(), 900);
        Assert.assertEquals(page, whole.subList(0, 5));
        Assert.assertTrue(dsg.readSince(before) <= 3 + 5,
                          "three links, then five instances, read " + dsg.readSince(before));
    }

    @Test
    public void givenAPagePastTheEnd_whenFollowing_thenEmptyAfterReadingEverything() {
        // Given
        Node type = uri("Type");
        CountingDataset dsg = classWithInstances(type, 50);
        long before = dsg.read.get();

        // When
        List<End> page = follow(dsg, type, INSTANCES.page(60, 10));

        // Then
        Assert.assertEquals(page, List.of());
        Assert.assertEquals(dsg.readSince(before), 100L);
    }
}
