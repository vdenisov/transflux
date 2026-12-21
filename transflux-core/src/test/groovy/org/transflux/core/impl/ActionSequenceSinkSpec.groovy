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
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.transition.Transition
import spock.lang.Specification
import spock.lang.Unroll

import java.util.function.Consumer
import java.util.function.Predicate

/**
 * The member grammar's shared storage and guards, driven directly, plus the one thing that cannot
 * be checked from the sink alone: that every owning def reaches it. What each owner does with the
 * grammar beyond that is covered by {@code OperationDefImplSpec} and {@code ChoiceDefImplSpec}.
 */
class ActionSequenceSinkSpec extends Specification {

    static class NoopStep implements Step<Object, Object> {
        @Override
        void execute(Object entity, Object context, Transition transition) {
        }
    }

    static class Owner extends ConfigurableDefImpl {
        Owner() {
            super(null)
        }

        @Override
        protected String defLabel() {
            return "owner 'o1'"
        }
    }

    def 'members are kept in declaration order, whatever the verb'() {
        given:
        def owner = openOwner()
        def sink = sinkFor(owner)

        when:
        sink.run('a')
        sink.step('b', new NoopStep())
        sink.choice('c', { cond -> cond })
        sink.operation('d', { op -> op })

        then:
        sink.members()*.id() == ['a', 'b', 'c', 'd']
    }

    def 'the member view is unmodifiable'() {
        given:
        def owner = openOwner()
        def sink = sinkFor(owner)
        sink.run('a')

        when:
        sink.members().clear()

        then:
        thrown(UnsupportedOperationException)
    }

    def 'a call-site mapper rides on the member reference'() {
        given:
        def owner = openOwner()
        def sink = sinkFor(owner)

        when:
        sink.run('a')
        sink.run('b', { entity, parent -> parent } as ContextMapper)
        sink.run('c', { entity, parent -> parent }, { parent, child -> })

        then:
        sink.members().collect { it.mapper() != null } == [false, true, true]
    }

    def 'every verb is gated by the configurer guard: #verb'() {
        given: 'a def whose configurer has returned'
        def owner = new Owner()

        when:
        call(sinkFor(owner))

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains(verb)
        e.message.contains("owner 'o1'")

        where:
        verb        | call
        'run'       | { target -> target.run('a') }
        'step'      | { target -> target.step('a', new NoopStep()) }
        'choice'    | { target -> target.choice('a', { cond -> cond }) }
        'operation' | { target -> target.operation('a', { op -> op }) }
    }

    @Unroll
    def 'the instance-form step names the argument it rejected: #bad'() {
        given: 'every other verb labels its own arguments; this one used to let the ref do it'
        def owner = openOwner()
        def sink = sinkFor(owner)

        when:
        call.call(sink)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == expected

        where:
        bad           | call                              || expected
        'a blank id'  | { it.step('  ', new NoopStep()) } || 'Step ID cannot be null or blank'
        'a null id'   | { it.step(null, new NoopStep()) } || 'Step ID cannot be null or blank'
        'a null step' | { it.step('a', (Step) null) }     || 'Step cannot be null'
    }

    def 'a declaration is checked against its siblings once it is complete: #verb'() {
        given: 'a configurer that throws before it returns'
        def sink = sinkFor(openOwner())

        when:
        call(sink)

        then:
        thrown(IllegalStateException)

        when: 'the id it would have declared is still free'
        sink.step('a', new NoopStep())

        then:
        sink.members()*.id() == ['a']

        where:
        verb        | call
        'step'      | { target -> target.step('a', { s -> throw new IllegalStateException() } as Consumer) }
        'choice'    | { target -> target.choice('a', { c -> throw new IllegalStateException() } as Consumer) }
        'operation' | { target -> target.operation('a', { op -> throw new IllegalStateException() } as Consumer) }
    }

    def 'an id declared in place may not repeat, nor equal an id run beside it: #scenario'() {
        given:
        def sink = sinkFor(openOwner())

        when:
        calls.each { it.call(sink) }

        then:
        def e = thrown(TransfluxValidationException)
        e.message == expected

        where:
        scenario             | calls                                                                   || expected
        'declared twice'     | [{ it.step('a', new NoopStep()) }, { it.operation('a', { op -> op }) }] || "Operation id 'a' is already declared in place in owner 'o1'; an action declared in place is named by its path, so its id is unique among the actions under its parent - give one of them another id"
        'run, then declared' | [{ it.run('a') }, { it.step('a', new NoopStep()) }]                     || "owner 'o1' runs 'a' by reference and declares an action 'a' in place; both would report the same path, so give the one declared in place another id"
        'declared, then run' | [{ it.choice('a', { c -> c }) }, { it.run('a') }]                       || "owner 'o1' runs 'a' by reference and declares an action 'a' in place; both would report the same path, so give the one declared in place another id"
    }

    def 'one id run twice is one registration named twice'() {
        given:
        def sink = sinkFor(openOwner())

        when:
        sink.run('a')
        sink.run('a', { entity, parent -> parent } as ContextMapper)

        then:
        sink.members()*.id() == ['a', 'a']
    }

    @Unroll
    def '#owner.name: #shape.name records its member on the owner\'s sink'() {
        given:
        def def_ = owner.open()

        when:
        shape.call(def_)

        then:
        owner.members(def_)*.id() == ['a']

        where:
        [owner, shape] << [OWNERS, SHAPES].combinations()
    }

    /**
     * The five positions that hold an ordered member list. Each reaches a sink of its own through
     * the shared delegate, so an inherited signature proves nothing about the sink behind it.
     */
    private static final List<Map> OWNERS = [
        [name    : 'operation',
         open    : { def d = new OperationDefImpl<Object, Object>('op1', null); d.beginConfigurer(); d },
         members : { it.getMembers() }],
        [name    : 'branch',
         open    : { def d = new BranchDefImpl<Object, Object>('b1', new SiblingIds("choice 'c1'"), new ChoiceDefImpl<Object, Object>('c1', null)); d.beginConfigurer(); d },
         members : { it.getMembers() }],
        [name    : 'default branch',
         open    : { def d = new DefaultBranchDefImpl<Object, Object>(new SiblingIds("choice 'c1'"), new ChoiceDefImpl<Object, Object>('c1', null)); d.beginConfigurer(); d },
         members : { it.getMembers() }],
        [name    : 'transition body',
         open    : { def d = new TransitionDefImpl<Object, Object>(new StateMachineDefImpl(Object), 't1', ['s1'], 's2', Object); d.beginConfigurer(); d },
         members : { it.getActionDef().getMembers() }],
        [name    : 'async actions',
         open    : {
             def d = OperationDefImpl.<Object, Object> transitionAsyncActions('t1', new SiblingIds("transition 't1'"))
             d.beginConfigurer()
             new AsyncActionsDefImpl<Object, Object>(d)
         },
         members : { it.sequenceSink().members() }],
    ]

    private static final Consumer BRANCHES = { cs ->
        cs.branch('taken', { b -> b.condition('always', { e -> true } as Predicate) } as Consumer)
    } as Consumer

    private static final List<Map> SHAPES = [
        [name: 'step(id, action)', call: { it.step('a', new NoopStep()) }],
        [name: 'step(id, cfg)', call: { it.step('a', { s -> s.using(new NoopStep()) } as Consumer) }],
        [name: 'operation(id, cfg)', call: { it.operation('a', { op -> op } as Consumer) }],
        [name: 'choice(id, cfg)', call: { it.choice('a', BRANCHES) }],
    ]

    private static ActionSequenceSink<Object, Object> sinkFor(Owner owner) {
        new ActionSequenceSink<Object, Object>(owner, new SiblingIds("owner 'o1'"))
    }

    private static Owner openOwner() {
        def owner = new Owner()
        owner.beginConfigurer()
        return owner
    }
}
