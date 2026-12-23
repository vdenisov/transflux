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
import org.transflux.core.action.ActionListener
import org.transflux.core.action.Step
import org.transflux.core.condition.Condition
import org.transflux.core.exception.TransfluxReentrancyException
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.state.StateApplier
import org.transflux.core.state.StateListener
import org.transflux.core.state.StateResolver
import org.transflux.core.transition.TransitionListener
import spock.lang.Specification

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.function.Consumer
import java.util.function.Predicate
import java.util.function.Supplier

/**
 * The execution id: where it is drawn, what reaches it, and what a failing factory does.
 */
class StateMachineImplExecutionIdSpec extends Specification {

    static final long WAIT_SECONDS = 5

    static class Entity {
        String state

        Entity(String state) {
            this.state = state
        }
    }

    StateMachine<Entity> sm
    ExecutorService executor

    def cleanup() {
        sm?.close()
        executor?.shutdownNow()
    }

    // --- the default ---

    def 'without a factory each execution gets its own version 4 UUID'() {
        given:
        sm = build({ smd -> }, { t -> })

        when:
        def first = sm.entity(new Entity('s1')).transitionTo('s2')
        def second = sm.entity(new Entity('s1')).transitionTo('s2')

        then:
        [first, second].every {
            def uuid = UUID.fromString(it.executionId)
            uuid.version() == 4 && uuid.variant() == 2
        }
        first.executionId != second.executionId
    }

    // --- what reaches it ---

    def 'one id reaches every piece of host code the execution runs, and the result'() {
        given:
        def seen = new ConcurrentLinkedQueue<String>()
        def loops = 0
        sm = build({ smd -> smd
            .withExecutionIdFactory({ 'ex-1' } as Supplier<String>)
            .onAnyTransitionStart('start', { e, c, x -> seen << "start:${x.transition().executionId}" } as TransitionListener)
            .onAnyTransitionComplete('complete', { e, c, x -> seen << "complete:${x.transition().executionId}" } as TransitionListener)
            .onAnyActionStart('action', { e, c, x -> seen << "action:${x.transition().executionId}" } as ActionListener)
            .onAnyStateExit('exit', { e, c, x -> seen << "exit:${x.transition().executionId}" } as StateListener)
            .onAnyStateEntry('entry', { e, c, x -> seen << "entry:${x.transition().executionId}" } as StateListener)
        }, { t -> t
            .preCondition('pre', { e, c, tr -> seen << "pre:${tr.executionId}"; true } as Condition)
            .postCondition('post', { e, c, tr -> seen << "post:${tr.executionId}"; true } as Condition)
            .step('work', { e, c, tr -> seen << "step:${tr.executionId}" } as Step)
            .choice('route', { cs -> cs
                .branch('only', { b -> b
                    .condition('pick', { e, c, tr -> seen << "branch:${tr.executionId}"; true } as Condition)
                    .step('picked', { e, c, tr -> } as Step) }) })
            .step('loop', { s -> s
                .using({ e, c, tr -> } as Step)
                .repeatWhile('again', { e, c, tr -> seen << "loop:${tr.executionId}"; loops++ < 1 } as Condition) })
        })

        when:
        def result = sm.entity(new Entity('s1')).transitionTo('s2')

        then:
        result.success
        result.executionId == 'ex-1'
        seen*.toString().collect { it.split(':')[0] }.toSet() ==
            ['pre', 'start', 'action', 'step', 'branch', 'loop', 'post', 'complete', 'exit', 'entry'] as Set
        seen*.toString().every { it.endsWith(':ex-1') }
    }

    def 'a rejected result carries the id, and the rejected hook sees it'() {
        given:
        def rejectedSeen = []
        sm = build({ smd -> smd
            .withExecutionIdFactory({ 'ex-rejected' } as Supplier<String>)
            .onAnyTransitionRejected('rejected', { e, c, x -> rejectedSeen << x.transition().executionId } as TransitionListener)
        }, { t -> t.preCondition('never', { Entity e -> false } as Predicate) })

        when:
        def result = sm.entity(new Entity('s1')).transitionTo('s2')

        then:
        !result.success
        result.executionId == 'ex-rejected'
        rejectedSeen == ['ex-rejected']
    }

    def 'a failed result carries the id, and the error hook sees it'() {
        given:
        def errorSeen = []
        sm = build({ smd -> smd
            .withExecutionIdFactory({ 'ex-failed' } as Supplier<String>)
            .onAnyTransitionError('error', { e, c, x -> errorSeen << x.transition().executionId } as TransitionListener)
        }, { t -> t.step('boom', { e, c, tr -> throw new IllegalStateException('boom') } as Step) })

        when:
        def result = sm.entity(new Entity('s1')).transitionTo('s2')

        then:
        !result.success
        result.executionId == 'ex-failed'
        errorSeen == ['ex-failed']
    }

    def 'async actions and an async listener carry the transition id, async actions on the transition\'s own view'() {
        given:
        executor = Executors.newSingleThreadExecutor()
        def done = new CountDownLatch(2)
        def seen = new ConcurrentLinkedQueue<String>()
        def views = new ConcurrentLinkedQueue()
        sm = build({ smd -> smd
            .withAsyncExecutor(executor)
            .withExecutionIdFactory({ 'ex-async' } as Supplier<String>)
            .onAnyTransitionComplete('audit', { l ->
                l.using({ e, c, x -> seen << "listener:${x.transition().executionId}"; done.countDown() } as TransitionListener)
                 .withAsync()
            } as Consumer)
        }, { t -> t
            .step('now', { e, c, tr -> views << tr } as Step)
            .asyncActions({ a -> a
                .step('later', { e, c, tr -> views << tr; seen << "async:${tr.executionId}"; done.countDown() } as Step) })
        })

        when:
        def result = sm.entity(new Entity('s1')).transitionTo('s2')

        then:
        result.executionId == 'ex-async'
        done.await(WAIT_SECONDS, TimeUnit.SECONDS)
        seen*.toString().toSet() == ['listener:ex-async', 'async:ex-async'] as Set
        views.size() == 2
        views.toList()[0].is(views.toList()[1])
    }

    // --- the factory ---

    def 'the factory is called once per execution, on the calling thread'() {
        given:
        def calls = []
        sm = build({ smd -> smd.withExecutionIdFactory({ calls << Thread.currentThread(); "ex-${calls.size()}".toString() } as Supplier<String>) },
                   { t -> t.step('work', { e, c, tr -> } as Step) })

        when:
        def result = sm.entity(new Entity('s1')).transitionTo('s2')

        then:
        result.executionId == 'ex-1'
        calls == [Thread.currentThread()]
    }

    def 'a query, a probe and an event which fires nothing draw no id, and a probe sees none'() {
        given:
        def calls = 0
        def probed = []
        sm = build({ smd -> smd.withExecutionIdFactory({ calls++; 'ex' } as Supplier<String>) }, { t -> t
            .manualTrigger('go')
            .eventTrigger('paid', { e -> e.withEventId('PAID').filter({ Object payload -> false } as Predicate) })
            .preCondition('probe', { e, c, tr -> probed << tr.executionId; true } as Condition)
        })
        def entity = new Entity('s1')

        when:
        sm.entity(entity).canFire('go')
        sm.entity(entity).canExecute('t')
        sm.entity(entity).canTransitionTo('s2')
        sm.entity(entity).availableTransitions()
        def processed = sm.entity(entity).processEvent('PAID', new Object())

        then:
        !processed.fired()
        calls == 0
        probed == [null, null, null, null]
    }

    def 'a factory which #outcome fails the call with nothing run, and the next call goes through'() {
        given:
        def ran = []
        def failing = true
        sm = build({ smd -> smd.withExecutionIdFactory({ failing ? factory.call() : 'ex-ok' } as Supplier<String>) },
                   { t -> t
                       .preCondition('pre', { e, c, tr -> ran << 'pre'; true } as Condition)
                       .eventTrigger('paid', { e -> e.withEventId('PAID') }) })
        def entity = new Entity('s1')

        when:
        sm.entity(entity).transitionTo('s2')

        then:
        def e = thrown(TransfluxValidationException)
        e.message.startsWith(message)
        ran.isEmpty()
        entity.state == 's1'

        when:
        sm.entity(entity).processEvent('PAID', new Object())

        then:
        def fromEvent = thrown(TransfluxValidationException)
        fromEvent.message.startsWith(message)
        ran.isEmpty()

        when: 'the reentrancy guard was released, so nothing is left holding it'
        failing = false
        def result = sm.entity(entity).transitionTo('s2')

        then:
        result.success
        result.executionId == 'ex-ok'

        where:
        outcome         | factory                                     || message
        'throws'        | { throw new IllegalStateException('nope') } || "Execution id factory failed for transition 't': java.lang.IllegalStateException"
        'returns null'  | { null }                                    || "Execution id factory returned null for transition 't'"
        'returns blank' | { '  ' }                                    || "Execution id factory returned a blank id for transition 't'"
    }

    def 'a reentrant call is refused before the factory runs, so a failing factory cannot hide it'() {
        given:
        def calls = 0
        def entity = new Entity('s1')
        sm = build({ smd -> smd.withExecutionIdFactory({
            if (calls++ > 0) {
                throw new IllegalStateException('only one id per request')
            }
            'ex-outer'
        } as Supplier<String>) }, { t -> t
            .step('reenter', { e, c, tr -> sm.entity(e).transitionTo('s2') } as Step)
        })

        when:
        def result = sm.entity(entity).transitionTo('s2')

        then:
        !result.success
        result.executionId == 'ex-outer'
        result.error instanceof TransfluxReentrancyException
        calls == 1
    }

    def 'a null factory is refused'() {
        when:
        new StateMachineDefImpl<Entity>(Entity).withExecutionIdFactory(null)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == 'Execution id factory cannot be null'
    }

    def 'the factory is the definition\'s: a replacement which declares none draws random ids'() {
        given:
        sm = build({ smd -> smd.withExecutionIdFactory({ 'host-id' } as Supplier<String>) }, { t -> })

        when:
        def before = sm.entity(new Entity('s1')).transitionTo('s2')
        sm.replaceDefinition(definition({ smd -> }, { t -> }))
        def after = sm.entity(new Entity('s1')).transitionTo('s2')

        then:
        before.executionId == 'host-id'
        UUID.fromString(after.executionId).version() == 4
    }

    private static StateMachine<Entity> build(Consumer<StateMachineDef<Entity>> smConfig, Consumer transition) {
        return definition(smConfig, transition).build()
    }

    private static StateMachineDef<Entity> definition(Consumer<StateMachineDef<Entity>> smConfig, Consumer transition) {
        def smd = new StateMachineDefImpl<Entity>(Entity)
        StateMachineDef<Entity> builder = smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .withStateApplier({ e, s -> e.state = s } as StateApplier<Entity>)
        smConfig.accept(builder)
        builder.state('s1')
            .transition('t', 's1', 's2', transition)
            .state('s2')
        return smd
    }
}
