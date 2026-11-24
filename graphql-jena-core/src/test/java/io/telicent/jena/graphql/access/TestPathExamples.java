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
import org.apache.jena.sparql.core.DatasetGraph;
import org.apache.jena.sparql.core.DatasetGraphFactory;
import org.apache.jena.sparql.core.Quad;
import org.apache.jena.system.Txn;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The worked examples of docs/graph-access.md: shortcut paths of the IES ontology, each followed on a small IES-shaped
 * dataset.  The ontology's terms appear only here, as the predicates a fetcher would supply.
 */
public class TestPathExamples {

    private static final String IES = "http://ies.data.gov.uk/ontology/ies4#";
    private static final String DATA = "https://example.org/data#";
    private static final Node IS_REPRESENTED_AS = ies("isRepresentedAs");
    private static final Node REPRESENTATION_VALUE = ies("representationValue");
    private static final Node IS_STATE_OF = ies("isStateOf");
    private static final Node IN_LOCATION = ies("inLocation");
    private static final Node IS_PARTICIPATION_OF = ies("isParticipationOf");
    private static final Node IS_PARTICIPANT_IN = ies("isParticipantIn");
    private static final Node HAS_CHARACTERISTIC = ies("hasCharacteristic");
    private static final Node HAS_VALUE = ies("hasValue");
    private static final Node MEASURE_UNIT = ies("measureUnit");

    private static Node ies(String local) {
        return NodeFactory.createURI(IES + local);
    }

    private static Node data(String local) {
        return NodeFactory.createURI(DATA + local);
    }

    private static Node text(String s) {
        return NodeFactory.createLiteralString(s);
    }

    private static final Node ALICE = data("alice"), BOB = data("bob"), CAROL = data("carol");

    private static DatasetGraph ies() {
        DatasetGraph dsg = DatasetGraphFactory.createTxnMem();
        Txn.executeWrite(dsg, () -> {
            add(dsg, ALICE, IS_REPRESENTED_AS, data("aliceName"));
            add(dsg, data("aliceName"), REPRESENTATION_VALUE, text("Alice"));
            add(dsg, BOB, IS_REPRESENTED_AS, data("bobName"));
            add(dsg, data("bobName"), REPRESENTATION_VALUE, text("Bob"));
            // Alice's state, in London
            add(dsg, data("aliceInLondon"), IS_STATE_OF, ALICE);
            add(dsg, data("aliceInLondon"), IN_LOCATION, data("london"));
            // A meeting with Alice, Bob and Carol taking part
            for (Node who : List.of(ALICE, BOB, CAROL)) {
                Node participation = data(who.getLocalName() + "AtMeeting");
                add(dsg, participation, IS_PARTICIPATION_OF, who);
                add(dsg, participation, IS_PARTICIPANT_IN, data("meeting"));
            }
            // Alice's height and weight, each a value and a unit
            for (String[] m : new String[][] { { "height", "1.7", "metre" }, { "weight", "60", "kilogram" } }) {
                Node c = data("alice" + m[0]);
                add(dsg, ALICE, HAS_CHARACTERISTIC, c);
                add(dsg, c, HAS_VALUE, data("alice" + m[0] + "Value"));
                add(dsg, data("alice" + m[0] + "Value"), REPRESENTATION_VALUE, text(m[1]));
                add(dsg, c, MEASURE_UNIT, data(m[2]));
            }
        });
        return dsg;
    }

    private static void add(DatasetGraph dsg, Node s, Node p, Node o) {
        dsg.add(Quad.create(Quad.defaultGraphIRI, s, p, o));
    }

    private static List<List<End>> follow(DatasetGraph dsg, List<Node> starts, Path path) {
        return Txn.calculateRead(dsg, () -> new DefaultGraphAccess().follow(dsg, starts, path));
    }

    private static Set<Node> nodes(List<End> ends) {
        Set<Node> out = new HashSet<>();
        ends.forEach(e -> out.add(e.node()));
        return out;
    }

    @Test
    public void givenEntities_whenFollowingTheNamePath_thenEachGetsItsNameInOneCall() {
        Path name = Path.of(Step.out(IS_REPRESENTED_AS), Step.out(REPRESENTATION_VALUE).to(EndKind.LITERAL));

        List<List<End>> names = follow(ies(), List.of(ALICE, BOB, CAROL), name);

        Assert.assertEquals(nodes(names.get(0)), Set.of(text("Alice")));
        Assert.assertEquals(nodes(names.get(1)), Set.of(text("Bob")));
        Assert.assertEquals(names.get(2), List.of());
    }

    @Test
    public void givenAnEntityWithAState_whenFollowingTheStatePath_thenItsAttributesComeWithTheirPredicates() {
        Path stateAttributes = Path.of(Step.in(IS_STATE_OF), Step.out().to(EndKind.NODE)).withPredicates();

        List<End> attributes = follow(ies(), List.of(ALICE), stateAttributes).get(0);

        // The state's link back to Alice is a node too; the location is the attribute a field would keep
        Assert.assertTrue(attributes.contains(new End(data("london"), IN_LOCATION, 0, 0)), attributes.toString());
    }

    @Test
    public void givenAMeeting_whenFollowingTheCoParticipantPath_thenTheOthersAreFoundAndNotTheStart() {
        Path coParticipants = Path.of(Step.in(IS_PARTICIPATION_OF), Step.out(IS_PARTICIPANT_IN),
                                      Step.in(IS_PARTICIPANT_IN), Step.out(IS_PARTICIPATION_OF)).excludingStart();

        List<List<End>> others = follow(ies(), List.of(ALICE, BOB), coParticipants);

        Assert.assertEquals(nodes(others.get(0)), Set.of(BOB, CAROL));
        Assert.assertEquals(nodes(others.get(1)), Set.of(ALICE, CAROL));
    }

    @Test
    public void givenMeasures_whenFollowingTheMeasurePath_thenValuesAndUnitsArePairedByGroup() {
        Path measures = Path.of(Step.out(HAS_CHARACTERISTIC))
                            .branches(List.of(Step.out(HAS_VALUE), Step.out(REPRESENTATION_VALUE).to(EndKind.LITERAL)),
                                      List.of(Step.out(MEASURE_UNIT)));

        List<End> ends = follow(ies(), List.of(ALICE), measures).get(0);

        Map<Integer, Map<Integer, Node>> byGroup = new HashMap<>();
        ends.forEach(e -> byGroup.computeIfAbsent(e.group(), g -> new HashMap<>()).put(e.branch(), e.node()));
        Set<List<Node>> pairs = new HashSet<>();
        byGroup.values().forEach(m -> pairs.add(List.of(m.get(0), m.get(1))));
        Assert.assertEquals(pairs, Set.of(List.of(text("1.7"), data("metre")), List.of(text("60"), data("kilogram"))));
    }
}
