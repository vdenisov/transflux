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

import org.transflux.core.action.ContextMapper
import org.transflux.core.action.Step
import spock.lang.Specification
import spock.lang.Unroll

import java.util.function.Consumer

/**
 * The member grammar is written once, on ActionSequenceDelegate: every verb records what it
 * declares on the position's sink, with the call-site mapper its signature asks for, and every
 * position wires itself to that one grammar.
 */
class ActionSequenceDelegateSpec extends Specification {

    static class Ctx {}

    static final Step ACTION = { e, c, t -> } as Step
    static final ContextMapper MAPPER = { entity, p -> new Ctx() } as ContextMapper
    static final Consumer STEP = { s -> s.using(ACTION) } as Consumer
    static final Consumer CHOICE = { c -> } as Consumer
    static final Consumer OPERATION = { o -> } as Consumer

    @Unroll
    def '#verb records the member its signature declares'() {
        given:
        def owner = new OperationDefImpl<Object, Object>('op', null).tap { beginConfigurer() }

        when:
        def returned = call.call(owner)

        then: 'the verb returns the position, so a chain continues on it'
        returned.is(owner)

        and:
        def member = owner.sequenceSink().members().last()
        member.getClass().simpleName == ref
        member.id() == 'x'
        (member.mapper() != null) == mapped

        where:
        verb                  | call                                                    || ref               | mapped
        'run'                 | { d -> d.run('x') }                                     || 'ById'            | false
        'run inline mapper'   | { d -> d.run('x', MAPPER) }                             || 'ById'            | true
        'run with write-back' | { d -> d.run('x', { e, c -> new Ctx() }, { c, n -> }) } || 'ById'            | true
        'step instance'       | { d -> d.step('x', ACTION) }                            || 'InlineInstance'  | false
        'step configurer'     | { d -> d.step('x', STEP) }                              || 'InlineDef'       | false
        'choice'              | { d -> d.choice('x', CHOICE) }                          || 'Choice'          | false
        'operation'           | { d -> d.operation('x', OPERATION) }                    || 'InlineOperation' | false
    }

    @Unroll
    def '#type declares no member verb of its own, so every position runs the one grammar'() {
        expect: 'a class method would beat the interface default and escape the table above'
        type.declaredMethods.findAll { !it.synthetic }*.name.toSet()
            .intersect(['run', 'step', 'choice', 'operation'].toSet()).isEmpty()

        where:
        type << [OperationDefImpl, BranchDefImpl, DefaultBranchDefImpl, TransitionDefImpl, AsyncActionsDefImpl]
    }

    @Unroll
    def '#position records its members on its own sink and returns itself'() {
        given:
        def owner = open.call()

        when:
        def returned = owner.run('x')

        then:
        returned.is(owner)
        owner.sequenceSink().members()*.id() == ['x']

        where:
        position           | open
        'an operation'     | { new OperationDefImpl<Object, Object>('op', null).tap { beginConfigurer() } }
        'a branch'         | { new BranchDefImpl<Object, Object>('b', new SiblingIds("choice 'c'"), new ChoiceDefImpl<Object, Object>('c', null)).tap { beginConfigurer() } }
        'a default branch' | { new DefaultBranchDefImpl<Object, Object>(new SiblingIds("choice 'c'"), new ChoiceDefImpl<Object, Object>('c', null)).tap { beginConfigurer() } }
        'a transition'     | { new TransitionDefImpl<Object, Object>(new StateMachineDefImpl(Object), 't', ['a'], 'b', Object).tap { beginConfigurer() } }
        'async actions'    | { asyncActions() }
    }

    private static AsyncActionsDefImpl<Object, Object> asyncActions() {
        def members = OperationDefImpl.<Object, Object> transitionAsyncActions('t', new SiblingIds("transition 't'"))
        members.beginConfigurer()
        return new AsyncActionsDefImpl<Object, Object>(members)
    }
}
