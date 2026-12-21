/*
 *
 *  * Copyright 2025 Victor Denisov
 *  *
 *  * Licensed under the Apache License, Version 2.0 (the "License");
 *  * you may not use this file except in compliance with the License.
 *  * You may obtain a copy of the License at
 *  *
 *  *     http://www.apache.org/licenses/LICENSE-2.0
 *  *
 *  * Unless required by applicable law or agreed to in writing, software
 *  * distributed under the License is distributed on an "AS IS" BASIS,
 *  * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  * See the License for the specific language governing permissions and
 *  * limitations under the License.
 *
 */
package org.transflux.dsl;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.transflux.core.StateMachine;
import org.transflux.core.StateMachineDef;
import org.transflux.core.Transflux;
import org.transflux.core.exception.TransfluxValidationException;

import static org.transflux.core.condition.Expression.spel;

/**
 * A state machine built and run from a class loader which can't see {@code spring-expression}.
 * It declares every condition, trigger and choice form which needs no expression, and then an
 * expression at every position which takes one, each of which must be refused.
 */
public final class WithoutSpring {

    /** The entity. */
    public static final class Item {
        String state = "s1";
        final List<String> trail = new ArrayList<>();
    }

    private WithoutSpring() {
    }

    /**
     * Builds the machine, drives it through every trigger kind, then declares an expression at
     * every position which takes one.
     *
     * @return one line per outcome, for the spec to assert on
     */
    public static List<String> run() {
        List<String> outcomes = new ArrayList<>();
        try (StateMachine<Item> sm = Transflux.defineStateMachine(Item.class)
                 .withStateResolver(item -> item.state)
                 .withStateApplier((item, state) -> item.state = state)
                 .condition("open", item -> true)
                 .state("s1")
                 .state("s2")
                 .state("s3")
                 .transition("go", "s1", "s2", t -> t
                     .manualTrigger("go-now")
                     .eventTrigger("paid", e -> e.onEvent("PAID").filter(payload -> "ok".equals(payload)))
                     .preCondition("open")
                     .preCondition("has-trail", item -> item.trail != null)
                     .choice("route", c -> c
                         .branch("always", b -> b
                             .condition("always", (item, ctx) -> true)
                             .step("mark", (item, ctx, view) -> item.trail.add("marked")))))
                 .transition("finish", "s2", "s3", t -> t
                     .dataTrigger("when-marked", d -> d.condition("marked", item -> item.trail.contains("marked"))))
                 .build()) {
            Item fired = new Item();
            outcomes.add("fire:" + sm.entity(fired).fire("go-now").success() + ":" + fired.state + ":" + fired.trail);
            outcomes.add("data:" + sm.entity(fired).processDataChange().fired() + ":" + fired.state);
            Item paid = new Item();
            outcomes.add("event:" + sm.entity(paid).processEvent("PAID", "ok").fired() + ":" + paid.state);
        }
        declare(outcomes, "registered condition", def -> def.condition("c", spel("true")));
        declare(outcomes, "scoped condition", def -> def.forContext(Object.class, s -> s.condition("c", spel("true"))));
        declare(outcomes, "pre-condition", def -> def.state("a").state("b")
            .transition("t", "a", "b", t -> t.preCondition("p", spel("true"))));
        declare(outcomes, "pre-condition, no id", def -> def.state("a").state("b")
            .transition("t", "a", "b", t -> t.preCondition(spel("true"))));
        declare(outcomes, "branch condition", def -> def.state("a").state("b")
            .transition("t", "a", "b", t -> t.choice("c", c -> c.branch("b", b -> b.condition(spel("true"))))));
        declare(outcomes, "loop condition", def -> def.state("a").state("b")
            .transition("t", "a", "b", t -> t.step("s", s -> s.repeatWhile("w", spel("true")))));
        declare(outcomes, "loop condition, no id", def -> def.state("a").state("b")
            .transition("t", "a", "b", t -> t.step("s", s -> s.repeatWhile(spel("true")))));
        declare(outcomes, "data trigger gate", def -> def.state("a").state("b")
            .transition("t", "a", "b", t -> t.dataTrigger("d", d -> d.condition(spel("true")))));
        declare(outcomes, "event filter", def -> def.state("a").state("b")
            .transition("t", "a", "b", t -> t.eventTrigger("e", e -> e.onEvent("E").filter(spel("true")))));
        return outcomes;
    }

    private static void declare(List<String> outcomes, String position, Consumer<StateMachineDef<Item>> declaration) {
        try {
            declaration.accept(Transflux.defineStateMachine(Item.class));
            outcomes.add(position + ": accepted");
        } catch (TransfluxValidationException e) {
            outcomes.add(position + ": " + e.getMessage());
        }
    }
}
