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
import org.transflux.core.action.Compensation
import org.transflux.core.action.Step
import org.transflux.core.exception.TransfluxConditionException
import org.transflux.core.state.StateApplier
import org.transflux.core.state.StateListener
import org.transflux.core.state.StateResolver
import org.transflux.core.transition.Transition
import org.transflux.core.transition.TransitionExecution
import org.transflux.core.transition.TransitionListener
import org.transflux.core.transition.TransitionPhase
import spock.lang.Specification
import spock.lang.Unroll

import java.util.function.Consumer
import java.util.function.Predicate

class StateMachineImplTransitionListenerSpec extends Specification {

    static class Entity {
        String state

        Entity(String state) {
            this.state = state
        }
    }


    def 'a successful transition notifies start then complete, and never error or rejected'() {
        given:
        def log = []
        def entity = new Entity('s1')
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', { t -> t
                .onStart('a', recorder(log, 'start'))
                .onComplete('b', recorder(log, 'complete'))
                .onError('c', recorder(log, 'error'))
                .onRejected('d', recorder(log, 'rejected')) })
            .state('s2') })

        when:
        def result = sm.entity(entity).transitionTo('s2')

        then:
        result.success
        log == ['start', 'complete']
    }

    @Unroll
    def 'a transition failing at #stage notifies start then error, and never complete or rejected'() {
        given:
        def log = []
        def entity = new Entity('s1')
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', { t -> t
                .onStart('a', recorder(log, 'start'))
                .onComplete('b', recorder(log, 'complete'))
                .onError('c', recorder(log, 'error'))
                .onRejected('d', recorder(log, 'rejected'))
                configure.call(t) })
            .state('s2') })

        when:
        def result = sm.entity(entity).transitionTo('s2')

        then:
        !result.success
        log == ['start', 'error']

        where:
        stage              | configure
        'the operation'    | { t -> t.step('op', { e, ctx, tr -> throw new IllegalStateException('boom') } as Step) }
        'a post-condition' | { t -> t.postCondition('never', { e -> false } as Predicate) }
    }

    @Unroll
    def 'a transition rejected by a pre-condition that #outcome notifies the rejected hook alone'() {
        given:
        def log = []
        def entity = new Entity('s1')
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', { t -> t
                .onStart('a', recorder(log, 'start'))
                .onComplete('b', recorder(log, 'complete'))
                .onError('c', recorder(log, 'error'))
                .onRejected('d', recorder(log, 'rejected'))
                .preCondition('gate', gate) })
            .state('s2') })

        when:
        def result = sm.entity(entity).transitionTo('s2')

        then:
        !result.success
        log == ['rejected']

        where:
        outcome            | gate
        'returns false'    | { e -> false } as Predicate
        'throws'           | { e -> throw new IllegalStateException('gate blew up') } as Predicate
    }

    def "the transition's own listeners run before the global ones, each in declaration order"() {
        given:
        def log = []
        def entity = new Entity('s1')
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', { t -> t
                .onStart('own-1', recorder(log, 'own-1'))
                .onStart('own-2', recorder(log, 'own-2')) })
            .state('s2')
            .onAnyTransitionStart('any-1', recorder(log, 'any-1'))
            .onAnyTransitionStart('any-2', recorder(log, 'any-2')) })

        when:
        sm.entity(entity).transitionTo('s2')

        then:
        log == ['own-1', 'own-2', 'any-1', 'any-2']
    }

    def 'a global listener fires for a transition that declares none of its own'() {
        given:
        def log = []
        def entity = new Entity('s1')
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', {})
            .state('s2')
            .onAnyTransitionStart('any-start', recorder(log, 'start'))
            .onAnyTransitionComplete('any-complete', recorder(log, 'complete')) })

        when:
        sm.entity(entity).transitionTo('s2')

        then:
        log == ['start', 'complete']
    }

    def 'the transition hooks interleave with the state hooks in execution-flow order'() {
        given:
        def log = []
        def entity = new Entity('s1')
        def sm = build({ d -> d
            .state('s1', { st -> st
                .onExit('leave', stateRecorder(log, 'state-exit')) })
            .transition('t', 's1', 's2', { t -> t
                .onStart('a', recorder(log, 'transition-start'))
                .onComplete('b', recorder(log, 'transition-complete'))
                .step('op', { e, ctx, tr -> log << 'operation' } as Step) })
            .state('s2', { st -> st.onEntry('enter', stateRecorder(log, 'state-entry')) }) })

        when:
        sm.entity(entity).transitionTo('s2')

        then:
        log == ['transition-start', 'operation', 'transition-complete', 'state-exit', 'state-entry']
    }

    def 'the completion payload carries the very result the caller receives'() {
        given:
        def captured = []
        def entity = new Entity('s1')
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', { t -> t
                .onComplete('capture', capturing(captured)) })
            .state('s2') })

        when:
        def result = sm.entity(entity).transitionTo('s2')

        then:
        captured.size() == 1

        and:
        TransitionExecution execution = captured.first()
        execution.phase() == TransitionPhase.COMPLETE
        execution.result().is(result)
        execution.firedBy() == null
        execution.transition().id == 't'
        execution.transition().sourceStateId == 's1'
        execution.transition().targetStateId == 's2'
    }

    def 'the start payload carries no result'() {
        given:
        def captured = []
        def entity = new Entity('s1')
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', { t -> t
                .onStart('capture', capturing(captured)) })
            .state('s2') })

        when:
        sm.entity(entity).transitionTo('s2')

        then:
        TransitionExecution execution = captured.first()
        execution.phase() == TransitionPhase.START
        execution.result() == null
    }

    def 'the error payload reports the failure and what was compensated'() {
        given:
        def captured = []
        def rolledBack = []
        def entity = new Entity('s1')
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', { t -> t
                .onError('capture', capturing(captured))
                .operation('op', { c -> c
                    .step('undoable', compensatingStep(rolledBack))
                    .step('boom', { e, ctx, tr -> throw new IllegalStateException('boom') } as Step) }) })
            .state('s2') })

        when:
        def result = sm.entity(entity).transitionTo('s2')

        then:
        !result.success
        rolledBack == ['undone']

        and:
        TransitionExecution execution = captured.first()
        execution.phase() == TransitionPhase.ERROR
        execution.result().is(result)
        execution.result().error.message == 'boom'
        execution.result().compensatedPath*.toString() == ['op/undoable']
    }

    def 'the rejected payload carries the very result the caller receives, naming the condition'() {
        given:
        def captured = []
        def entity = new Entity('s1')
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', { t -> t
                .preCondition('never', { e -> false } as Predicate)
                .onRejected('capture', capturing(captured)) })
            .state('s2') })

        when:
        def result = sm.entity(entity).transitionTo('s2')

        then:
        captured.size() == 1
        entity.state == 's1'

        and:
        TransitionExecution execution = captured.first()
        execution.phase() == TransitionPhase.REJECTED
        execution.result().is(result)
        execution.result().executedPath.isEmpty()
        execution.firedBy() == null
        execution.transition().executionId == result.executionId

        and:
        def error = execution.result().error as TransfluxConditionException
        error.conditionId == 'never'
        error.role == TransfluxConditionException.Role.PRE_CONDITION
    }

    def 'a pre-condition that throws reaches the rejected hook named, with what it threw as the cause'() {
        given:
        def captured = []
        def entity = new Entity('s1')
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', { t -> t
                .preCondition('gate', { e -> throw new IllegalStateException('gate blew up') } as Predicate)
                .onRejected('capture', capturing(captured)) })
            .state('s2') })

        when:
        def result = sm.entity(entity).transitionTo('s2')

        then:
        TransitionExecution execution = captured.first()
        execution.phase() == TransitionPhase.REJECTED
        execution.result().is(result)
        def error = result.error as TransfluxConditionException
        error.conditionId == 'gate'
        error.role == TransfluxConditionException.Role.PRE_CONDITION
        error.cause instanceof IllegalStateException
        !error.message.contains('gate blew up')
    }

    def 'an Error a pre-condition throws reaches the rejected hook, then propagates'() {
        given:
        def log = []
        def entity = new Entity('s1')
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', { t -> t
                .preCondition('gate', { e -> throw new AssertionError('gate') } as Predicate)
                .onError('error', recorder(log, 'error'))
                .onRejected('rejected', recorder(log, 'rejected')) })
            .state('s2') })

        when:
        sm.entity(entity).transitionTo('s2')

        then:
        thrown(AssertionError)
        log == ['rejected']
    }

    @Unroll
    def 'a rejection of a transition fired by the #dispatch trigger names that trigger'() {
        given:
        def captured = []
        def entity = new Entity('s1')
        def sm = build({ d -> d
            .state('s1')
            .transition('t-manual', 's1', 's2', { t -> t
                .manualTrigger('manual-go', { mt -> mt.preCondition('trigger-never', { e -> false } as Predicate) })
                .onRejected('capture-manual', capturing(captured)) })
            .transition('t-event', 's1', 's3', { t -> t
                .preCondition('never', { e -> false } as Predicate)
                .eventTrigger('event-go', { it.withEventId('EVT') })
                .onRejected('capture-event', capturing(captured)) })
            .state('s2')
            .state('s3') })

        when:
        fire.call(sm.entity(entity))

        then:
        captured.size() == 1
        TransitionExecution execution = captured.first()
        execution.firedBy().getId() == expectedTriggerId
        (execution.result().error as TransfluxConditionException).conditionId == expectedConditionId

        where:
        dispatch | fire                             || expectedTriggerId | expectedConditionId
        'manual' | { it.fire('manual-go') }         || 'manual-go'       | 'trigger-never'
        'event'  | { it.processEvent('EVT', null) } || 'event-go'        | 'never'
    }

    def "the transition's own rejected listeners run before the global ones"() {
        given:
        def log = []
        def entity = new Entity('s1')
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', { t -> t
                .preCondition('never', { e -> false } as Predicate)
                .onRejected('own', recorder(log, 'own')) })
            .state('s2')
            .onAnyTransitionRejected('any-1', recorder(log, 'any-1'))
            .onAnyTransitionRejected('any-2', { l -> l.using(recorder(log, 'any-2')) }) })

        when:
        sm.entity(entity).transitionTo('s2')

        then:
        log == ['own', 'any-1', 'any-2']
    }

    def 'a throwing rejected listener leaves the outcome untouched'() {
        given:
        def entity = new Entity('s1')
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', { t -> t
                .preCondition('never', { e -> false } as Predicate)
                .onRejected('boom', exploding(true)) })
            .state('s2') })

        when:
        def result = sm.entity(entity).transitionTo('s2')

        then:
        !result.success
        result.error instanceof TransfluxConditionException
        entity.state == 's1'
    }

    @Unroll
    def '#query notifies no hook, the rejected one included'() {
        given:
        def log = []
        def entity = new Entity('s1')
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', { t -> t
                .manualTrigger('go')
                .preCondition('never', { e -> false } as Predicate)
                .onRejected('rejected', recorder(log, 'rejected')) })
            .state('s2')
            .onAnyTransitionRejected('any', recorder(log, 'any')) })

        when:
        def answer = ask.call(sm.entity(entity))

        then:
        answer == false || answer == []
        log.isEmpty()

        where:
        query                  | ask
        'canTransitionTo'      | { it.canTransitionTo('s2') }
        'canFire'              | { it.canFire('go') }
        'canExecute'           | { it.canExecute('t') }
        'availableTransitions' | { it.availableTransitions() }
    }

    @Unroll
    def 'firedBy names the #dispatch trigger that caused the transition'() {
        given:
        def captured = []
        def entity = new Entity('s1')
        def sm = triggerMachine(captured)

        when:
        fire.call(sm.entity(entity))

        then:
        TransitionExecution execution = captured.first()
        execution.firedBy() != null
        execution.firedBy().getId() == expectedTriggerId

        where:
        dispatch  | fire                                    || expectedTriggerId
        'manual'  | { it.fire('manual-go') }                || 'manual-go'
        'event'   | { it.processEvent('EVT', null) }        || 'event-go'
        'data'    | { it.processDataChange() }              || 'data-go'
    }

    def 'firedBy is null when the host invoked the transition directly'() {
        given:
        def captured = []
        def entity = new Entity('s1')
        def sm = triggerMachine(captured)

        when:
        sm.entity(entity).execute('t-manual')

        then:
        captured.first().firedBy() == null
    }

    def 'the transition handed to a listener carries no way to dispatch actions'() {
        given:
        def failures = []
        def stepRuns = []
        def entity = new Entity('s1')
        def sm = build({ d -> d
            .step('side-effect', { e, ctx, tr -> stepRuns << 'ran' } as Step)
            .state('s1')
            .transition('t', 's1', 's2', { t -> t
                .onStart('meddler', { e, ctx, ex ->
                    try {
                        ex.transition().run('side-effect')
                    } catch (Exception caught) {
                        failures << caught.message
                    }
                } as TransitionListener) })
            .state('s2') })

        when:
        def result = sm.entity(entity).transitionTo('s2')

        then:
        result.success
        stepRuns.isEmpty()
        failures.size() == 1
    }

    @Unroll
    def 'a throwing #hook listener leaves the outcome untouched'() {
        given:
        def entity = new Entity('s1')
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', { t -> t
                .onStart('a', exploding(hook == 'onStart'))
                .onComplete('b', exploding(hook == 'onComplete')) })
            .state('s2') })

        when:
        def result = sm.entity(entity).transitionTo('s2')

        then:
        result.success
        result.error == null
        result.compensatedPath.isEmpty()
        entity.state == 's2'

        where:
        hook << ['onStart', 'onComplete']
    }

    def 'a throwing listener does not suppress the ones declared after it'() {
        given:
        def log = []
        def entity = new Entity('s1')
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', { t -> t
                .onStart('boom', { e, ctx, ex -> throw new IllegalStateException('boom') } as TransitionListener)
                .onStart('after', recorder(log, 'after')) })
            .state('s2')
            .onAnyTransitionStart('global-after', recorder(log, 'global-after')) })

        when:
        def result = sm.entity(entity).transitionTo('s2')

        then:
        result.success
        log == ['after', 'global-after']
    }

    def 'the typed context reaches a transition listener as declared'() {
        given:
        def seen = []
        def context = new TypedContext('audit')
        def entity = new Entity('s1')
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', TypedContext, { t -> t
                .onComplete('capture', { Entity e, TypedContext ctx, TransitionExecution ex -> seen << ctx.tag }
                    as TransitionListener) })
            .state('s2') })

        when:
        sm.entity(entity).transitionTo('s2', context)

        then:
        seen == ['audit']
    }

    def 'a transition listener id declared in place claims nothing beyond its hook'() {
        given:
        def log = []
        def entity = new Entity('s1')
        def sm = build({ d -> d
            .state('s1', { st -> st.onExit('dup', stateRecorder(log, 'state-exit')) })
            .transition('t1', 's1', 's2', { t -> t
                .onStart('dup', recorder(log, 't1-start'))
                .onComplete('dup', recorder(log, 't1-complete')) })
            .transition('t2', 's1', 's3', { t -> t.onStart('dup', recorder(log, 't2-start')) })
            .transitionListener('dup', recorder(log, 'registered'))
            .state('s2')
            .state('s3') })

        when:
        def result = sm.entity(entity).execute('t1')

        then:
        result.success
        log == ['t1-start', 't1-complete', 'state-exit']
    }

    def 'building the same definition twice does not report its own listeners as duplicates'() {
        given:
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
           .state('s1')
           .transition('t', 's1', 's2', { t -> t.onStart('once', recorder([], 'x')) })
           .state('s2')

        when:
        smd.build()
        smd.build()

        then:
        noExceptionThrown()
    }

    static class TypedContext {
        String tag

        TypedContext(String tag) {
            this.tag = tag
        }
    }

    private static StateMachine<Entity> triggerMachine(List captured) {
        return build({ d -> d
            .state('s1')
            .transition('t-manual', 's1', 's2', { t -> t
                .manualTrigger('manual-go')
                .onStart('capture-manual', capturing(captured)) })
            .transition('t-event', 's1', 's3', { t -> t
                .eventTrigger('event-go', { it.withEventId('EVT') })
                .onStart('capture-event', capturing(captured)) })
            .transition('t-data', 's1', 's4', { t -> t
                .dataTrigger('data-go', { dt -> dt.condition('always', { e -> true } as Predicate) })
                .onStart('capture-data', capturing(captured)) })
            .state('s2')
            .state('s3')
            .state('s4') })
    }

    private static TransitionListener<Entity, Object> recorder(List log, String label) {
        return { e, ctx, ex -> log << label } as TransitionListener
    }

    private static TransitionListener<Entity, Object> capturing(List captured) {
        return { e, ctx, ex -> captured << ex } as TransitionListener
    }

    private static TransitionListener<Entity, Object> exploding(boolean explode) {
        return { e, ctx, ex ->
            if (explode) {
                throw new IllegalStateException('listener blew up')
            }
        } as TransitionListener
    }

    private static StateListener<Entity> stateRecorder(List log, String label) {
        return { e, ctx, change -> log << label } as StateListener
    }

    private static Step<Entity, Object> compensatingStep(List rolledBack) {
        return new Step<Entity, Object>() {
            @Override
            void execute(Entity entity, Object context, Transition transition) {
            }

            @Override
            Compensation<Entity, Object> getCompensation(Entity entity, Object context) {
                return { e, ctx, f -> rolledBack << 'undone' } as Compensation
            }
        }
    }

    private static StateMachine<Entity> build(Consumer<StateMachineDef<Entity>> cfg) {
        def smd = new StateMachineDefImpl<Entity>(Entity)
        StateMachineDef<Entity> builder = smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .withStateApplier({ e, s -> e.state = s } as StateApplier<Entity>)
        cfg.accept(builder)
        return smd.build()
    }
}
