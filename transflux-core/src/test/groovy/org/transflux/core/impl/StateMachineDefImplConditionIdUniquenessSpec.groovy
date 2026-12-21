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

package org.transflux.core.impl

import org.transflux.core.StateMachine
import org.transflux.core.StateMachineDef
import org.transflux.core.TestContext
import org.transflux.core.condition.Condition
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.action.Step
import org.transflux.core.state.StateApplier
import org.transflux.core.state.StateResolver
import org.transflux.core.transition.Transition
import spock.lang.Specification
import spock.lang.Unroll

import java.util.function.Consumer
import java.util.function.Predicate

import static org.transflux.core.condition.Expression.spel

/**
 * Covers condition ids: a registration claims its id in the namespace registered actions share,
 * while a condition declared in place claims nothing beyond the list it sits in.
 */
class StateMachineDefImplConditionIdUniquenessSpec extends Specification {

    static final Step STEP = { en, c, tr -> } as Step

    static final AlwaysTrue ALWAYS = new AlwaysTrue()

    static final String REFERENCE = 'give one of them another id, or declare it once and reference it by id.'

    static final String RENAME = 'give one of them another id.'

    static final Closure IN_TEST_CONTEXT_SCOPE = { d -> d.forContext(TestContext, { sc -> sc.condition('c', spel('true')) }) }

    static final Closure PRE_AND_POST = { t ->
        t.preCondition('shared', { en -> true } as Predicate).postCondition('shared', { en -> true } as Predicate)
    }

    static final Closure PRE_AND_BRANCH = { t ->
        t.preCondition('shared', { en -> true } as Predicate)
         .choice('route', { cs -> cs.branch('b1', { b -> b.condition('shared', { en -> false } as Predicate).step('s', STEP) }) })
    }

    static final Closure MANUAL_TRIGGER_TWICE = { t ->
        t.manualTrigger('m', { m -> m.preCondition('shared', ALWAYS).preCondition('shared', spel('true')) })
    }

    static class OtherContext {}

    @Unroll
    def 'a condition declared in place may share its id with one on another list: #site'() {
        when:
        def sm = build({ d -> d.state('s1')
            .transition('t1', 's1', 's2', first)
            .transition('t2', 's1', 's3', second)
            .state('s2')
            .state('s3') })

        then:
        sm != null

        where:
        site              | first                                                                                            | second
        'two transitions' | { t -> t.preCondition('shared', { en -> true } as Predicate) }                                   | { t -> t.preCondition('shared', { en -> false } as Predicate) }
        'pre and post'    | PRE_AND_POST                                                                                     | { t -> }
        'expressions'     | { t -> t.preCondition('shared', spel('true')) }                                                  | { t -> t.preCondition('shared', spel('false')) }
        'manual triggers' | { t -> t.manualTrigger('m1', { mt -> mt.preCondition('shared', { en -> true } as Predicate) }) } | { t -> t.manualTrigger('m2', { mt -> mt.preCondition('shared', { en -> false } as Predicate) }) }
        'data gates'      | { t -> t.dataTrigger('d1', { dt -> dt.condition('shared', { en -> true } as Predicate) }) }      | { t -> t.dataTrigger('d2', { dt -> dt.condition('shared', { en -> false } as Predicate) }) }
        'a branch'        | PRE_AND_BRANCH                                                                                   | { t -> }
    }

    def 'a condition declared in place may share its id with a registration: #registered, and runs as declared'() {
        given:
        def sm = build({ d -> register(d)
            .state('s1')
            .transition('t', 's1', 's2', { t -> t.preCondition('shared', { en -> false } as Predicate) })
            .state('s2') })

        when:
        def result = sm.entity(new Entity('s1')).transitionTo('s2')

        then: 'the one declared in place rejected; the registration would have held'
        !result.success
        result.error.message.contains("'shared'")

        where:
        registered    | register
        'a step'      | { d -> d.step('shared', STEP) }
        'a condition' | { d -> d.condition('shared', { en -> true } as Predicate) }
    }

    def 'an id appears once per list where a condition is declared in it: #scenario'() {
        when:
        build({ d -> d.state('s1')
            .transition('t', 's1', 's2', cfg)
            .state('s2') })

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "Condition id 'shared' appears twice among the ${list} conditions of ${owner}; a condition".toString() +
            ' declared in place is named by its list, so give one of them another id'

        where:
        scenario                | cfg                                                                              || list            | owner
        'two pre-conditions'    | { t -> t.preCondition('shared', ALWAYS).preCondition('shared', spel('true')) }   || 'preCondition'  | "transition 't'"
        'two post-conditions'   | { t -> t.postCondition('shared', spel('true')).postCondition('shared', ALWAYS) } || 'postCondition' | "transition 't'"
        'a reference, declared' | { t -> t.preCondition('shared').preCondition('shared', ALWAYS) }                 || 'preCondition'  | "transition 't'"
        'declared, a reference' | { t -> t.preCondition('shared', ALWAYS).preCondition('shared') }                 || 'preCondition'  | "transition 't'"
        'a manual trigger'      | MANUAL_TRIGGER_TWICE                                                             || 'preCondition'  | "manual trigger 'm'"
    }

    def 'referencing one registered condition from many sites stays legal'() {
        when: 'both transitions reference the same registered id, one of them twice'
        def sm = build({ d -> d
            .condition('registered', { e -> true } as Predicate)
            .state('s1')
            .transition('t1', 's1', 's2', { t -> t.preCondition('registered').preCondition('registered') })
            .transition('t2', 's1', 's3', { t -> t.preCondition('registered') })
            .state('s2')
            .state('s3') })

        then:
        sm != null
    }

    def 'id-less expression conditions never collide'() {
        when: 'two sites declare the same expression with no explicit id'
        def sm = build({ d -> d.state('s1')
            .transition('t1', 's1', 's2', { t -> t.preCondition(spel('true')).preCondition(spel('true')) })
            .transition('t2', 's1', 's3', { t -> t.preCondition(spel('true')) })
            .state('s2')
            .state('s3') })

        then:
        sm != null
    }

    def 'a clash names both kinds, not the classes behind them: #clash'() {
        when:
        build({ d -> cfg(d)
            .state('s1')
            .transition('t', 's1', 's2', { t -> })
            .state('s2') })

        then:
        def e = thrown(TransfluxValidationException)
        e.message.startsWith(message)
        !e.message.contains('org.transflux')

        where:
        clash                           | cfg                                                                                                      || message
        'registered step and condition' | { d -> d.step('shared', STEP).condition('shared', spel('true')) }                                        || "Condition id 'shared' is already registered as a step."
        'registered operation and step' | { d -> d.step('leaf', STEP).operation('shared', Object, { op -> op.run('leaf') }).step('shared', STEP) } || "Step id 'shared' is already registered as an operation."
        'two registered steps'          | { d -> d.step('shared', STEP).step('shared', { en, c, tr -> } as Step) }                                 || "Step id 'shared' is already registered by another step."
    }

    def 'a clash advises referencing one declaration only where one could serve both: #clash'() {
        when:
        build({ d -> cfg(d)
            .state('s1')
            .transition('t', 's1', 's2', { t -> })
            .state('s2') })

        then:
        def e = thrown(TransfluxValidationException)
        e.message.endsWith(advice)

        where:
        clash                     | cfg                                                                                                      || advice
        'two steps'               | { d -> d.step('shared', STEP).step('shared', { en, c, tr -> } as Step) }                                 || REFERENCE
        'a step and an operation' | { d -> d.step('leaf', STEP).operation('shared', Object, { op -> op.run('leaf') }).step('shared', STEP) } || REFERENCE
        'two conditions'          | { d -> d.condition('shared', spel('true')).condition('shared', spel('false')) }                          || REFERENCE
        'a step and a condition'  | { d -> d.step('shared', STEP).condition('shared', spel('true')) }                                        || RENAME
    }

    def 'a condition registered again may not re-type the first registration: #scenario'() {
        given:
        def smd = new StateMachineDefImpl<Entity>(Entity)
        first.call(smd)

        when:
        second.call(smd)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == message

        where:
        scenario                 | first                                                 | second                                               || message
        'untyped, then typed'    | { d -> d.condition('c', ALWAYS) }                     | { d -> d.condition('c', TestContext, ALWAYS) }       || "Condition 'c' is registered without a context; registering it again against ${TestContext.name} would re-type it"
        'typed, then untyped'    | { d -> d.condition('c', TestContext, ALWAYS) }        | { d -> d.condition('c', ALWAYS) }                    || "Condition 'c' is registered against ${TestContext.name}; registering it again without one would re-type it"
        'expression, then typed' | { d -> d.condition('c', spel('true')) }               | { d -> d.condition('c', TestContext, spel('true')) } || "Condition 'c' is registered without a context; registering it again against ${TestContext.name} would re-type it"
        'typed, then forContext' | { d -> d.condition('c', OtherContext, spel('true')) } | IN_TEST_CONTEXT_SCOPE                                || "Condition 'c' is registered against ${OtherContext.name}; registering it again against ${TestContext.name} would re-type it"
    }

    def 'a condition registered again with the same context stays one registration, none being Object'() {
        given:
        def smd = new StateMachineDefImpl<Entity>(Entity)

        when:
        smd.condition('typed', TestContext, ALWAYS).condition('typed', TestContext, ALWAYS)
        smd.condition('untyped', spel('true')).condition('untyped', spel('true'))
        smd.condition('object', spel('true')).condition('object', Object, spel('true'))

        then:
        noExceptionThrown()
    }

    private static StateMachine<Entity> build(Consumer<StateMachineDef<Entity>> cfg) {
        def smd = new StateMachineDefImpl<Entity>(Entity)
        StateMachineDef<Entity> builder = smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .withStateApplier({ e, s -> e.state = s } as StateApplier<Entity>)
        cfg.accept(builder)
        return smd.build()
    }

    static class Entity {
        String state

        Entity(String state) {
            this.state = state
        }
    }

    static class AlwaysTrue implements Condition<Entity, TestContext> {
        @Override
        boolean test(Entity entity, TestContext context, Transition transition) {
            return true
        }
    }
}
