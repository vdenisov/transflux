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
 * declares on the position's sink, with the call-site mapper and declared context its signature
 * asks for, and every position wires itself to that one grammar.
 */
class ActionSequenceDelegateSpec extends Specification {

    static class Ctx {}

    static final Step ACTION = { e, c, t -> } as Step
    static final ContextMapper MAPPER = { p -> new Ctx() } as ContextMapper
    static final Consumer STEP = { s -> s.using(ACTION) } as Consumer
    static final Consumer CHOICE = { c -> } as Consumer
    static final Consumer OPERATION = { o -> } as Consumer

    @Unroll
    def '#verb records the member its signature declares'() {
        given:
        def owner = new OperationDefImpl<Object, Object>('op').tap { beginConfigurer() }

        when:
        def returned = call.call(owner)

        then: 'the verb returns the position, so a chain continues on it'
        returned.is(owner)

        and:
        def member = owner.sequenceSink().members().last()
        member.getClass().simpleName == ref
        member.id() == 'x'
        member.mapperRef().getClass().simpleName == mapper
        member.declaredContext() == context

        where:
        verb                                       | call                                                    || ref               | mapper         | context
        'run'                                      | { d -> d.run('x') }                                     || 'ById'            | 'PassThrough'  | null
        'run by mapper id'                         | { d -> d.run('x', 'm') }                                || 'ById'            | 'ById'         | null
        'run inline mapper'                        | { d -> d.run('x', MAPPER) }                             || 'ById'            | 'InlineMapper' | null
        'step instance'                            | { d -> d.step('x', ACTION) }                            || 'InlineInstance'  | 'PassThrough'  | null
        'step configurer'                          | { d -> d.step('x', STEP) }                              || 'InlineDef'       | 'PassThrough'  | null
        'choice'                                   | { d -> d.choice('x', CHOICE) }                          || 'Choice'          | 'PassThrough'  | null
        'operation'                                | { d -> d.operation('x', OPERATION) }                    || 'InlineOperation' | 'PassThrough'  | null
        'step instance typed'                      | { d -> d.step('x', Ctx, ACTION) }                       || 'InlineDef'       | 'PassThrough'  | Ctx
        'step instance typed, inline mapper'       | { d -> d.step('x', Ctx, MAPPER, ACTION) }               || 'InlineDef'       | 'InlineMapper' | Ctx
        'step instance typed, mapper id'           | { d -> d.step('x', Ctx, 'm', ACTION) }                  || 'InlineDef'       | 'ById'         | Ctx
        'step configurer typed'                    | { d -> d.step('x', Ctx, STEP) }                         || 'InlineDef'       | 'PassThrough'  | Ctx
        'step configurer typed, inline mapper'     | { d -> d.step('x', Ctx, MAPPER, STEP) }                 || 'InlineDef'       | 'InlineMapper' | Ctx
        'step configurer typed, mapper id'         | { d -> d.step('x', Ctx, 'm', STEP) }                    || 'InlineDef'       | 'ById'         | Ctx
        'choice typed'                             | { d -> d.choice('x', Ctx, CHOICE) }                     || 'Choice'          | 'PassThrough'  | Ctx
        'choice typed, inline mapper'              | { d -> d.choice('x', Ctx, MAPPER, CHOICE) }             || 'Choice'          | 'InlineMapper' | Ctx
        'choice typed, mapper id'                  | { d -> d.choice('x', Ctx, 'm', CHOICE) }                || 'Choice'          | 'ById'         | Ctx
        'operation typed'                          | { d -> d.operation('x', Ctx, OPERATION) }               || 'InlineOperation' | 'PassThrough'  | Ctx
        'operation typed, inline mapper'           | { d -> d.operation('x', Ctx, MAPPER, OPERATION) }       || 'InlineOperation' | 'InlineMapper' | Ctx
        'operation typed, mapper id'               | { d -> d.operation('x', Ctx, 'm', OPERATION) }          || 'InlineOperation' | 'ById'         | Ctx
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
        'an operation'     | { new OperationDefImpl<Object, Object>('op').tap { beginConfigurer() } }
        'a branch'         | { new BranchDefImpl<Object, Object>('b').tap { beginConfigurer() } }
        'a default branch' | { new DefaultBranchDefImpl<Object, Object>().tap { beginConfigurer() } }
        'a transition'     | { new TransitionDefImpl<Object, Object>(new StateMachineDefImpl(Object), 't', ['a'], 'b', Object).tap { beginConfigurer() } }
        'async actions'    | { asyncActions() }
    }

    private static AsyncActionsDefImpl<Object, Object> asyncActions() {
        def members = OperationDefImpl.<Object, Object> transitionAsyncActions('t')
        members.beginConfigurer()
        return new AsyncActionsDefImpl<Object, Object>(members)
    }
}
