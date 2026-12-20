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
import org.transflux.core.exception.TransfluxContextException
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.action.OperationDef
import org.transflux.core.action.ContextMapper
import org.transflux.core.action.Step
import org.transflux.core.state.StateResolver
import org.transflux.core.transition.Transition
import org.transflux.core.transition.TransitionDef
import spock.lang.Specification

import java.util.function.Consumer

class OperationDefImplMemberMappingSpec extends Specification {

    static class Entity {
        String state
        List<String> trail = []

        Entity(String state) {
            this.state = state
        }
    }

    static class OrderCtx {
        String orderId
        BigDecimal amount
        String chargeResult
    }

    static class PaymentCtx {
        String reference
        BigDecimal cents
        String result
    }

    /** Reusable step that knows only PaymentCtx — never sees any parent. */
    static class ChargeStep implements Step<Entity, PaymentCtx> {
        @Override
        void execute(Entity entity, PaymentCtx context, Transition transition) {
            context.result = 'charged-' + context.reference + '-' + context.cents
            entity.trail << ('charge:' + context.reference)
        }
    }

    static class OrderToPaymentMapper implements ContextMapper<Object, OrderCtx, PaymentCtx> {
        @Override
        PaymentCtx mapTo(Object entity, OrderCtx o) {
            def p = new PaymentCtx()
            p.reference = o.orderId
            p.cents = o.amount * 100
            return p
        }

        @Override
        void mapFrom(OrderCtx o, PaymentCtx p) {
            o.chargeResult = p.result
        }
    }

    def 'step-level mapping at call site via registered mapper id'() {
        given:
        def sm = build(
            { smd -> smd.step('charge', PaymentCtx, new ChargeStep())
                .mapper('order-to-payment', OrderCtx, PaymentCtx, new OrderToPaymentMapper()) },
            { t -> t.operation('outer', { OperationDef<Entity, OrderCtx> c ->
                c.run('charge', 'order-to-payment')
            }) })
        def entity = new Entity('s1')
        def ctx = new OrderCtx(orderId: 'ord-1', amount: 12.50)

        when:
        def result = sm.entity(entity).transitionTo('s2', ctx)

        then:
        result.success
        ctx.chargeResult == 'charged-ord-1-1250.00'
        entity.trail == ['charge:ord-1']
    }

    def 'step-level mapping at call site via inline ContextMapper instance'() {
        given:
        def sm = build(
            { smd -> smd.step('charge', PaymentCtx, new ChargeStep()) },
            { t -> t.operation('outer', { OperationDef<Entity, OrderCtx> c ->
                c.run('charge', new OrderToPaymentMapper())
            }) })
        def entity = new Entity('s1')
        def ctx = new OrderCtx(orderId: 'ord-2', amount: 5.00)

        when:
        def result = sm.entity(entity).transitionTo('s2', ctx)

        then:
        result.success
        ctx.chargeResult == 'charged-ord-2-500.00'
    }

    def 'step-level mapping at call site via an inline mapper lambda (read-only)'() {
        given:
        ContextMapper<Object, OrderCtx, PaymentCtx> mapTo = { entity, OrderCtx o ->
            def p = new PaymentCtx()
            p.reference = o.orderId
            p.cents = o.amount * 100
            return p
        }
        def sm = build(
            { smd -> smd.step('charge', PaymentCtx, new ChargeStep()) },
            { t -> t.operation('outer', { OperationDef<Entity, OrderCtx> c ->
                c.run('charge', mapTo)
            }) })
        def entity = new Entity('s1')
        def ctx = new OrderCtx(orderId: 'ord-3', amount: 3.00)

        when:
        def result = sm.entity(entity).transitionTo('s2', ctx)

        then:
        result.success
        ctx.chargeResult == null
        entity.trail == ['charge:ord-3']
    }

    def 'pass-through step ref with non-assignable component context is rejected at build'() {
        when:
        build(
            { smd -> smd.step('charge', PaymentCtx, new ChargeStep()) },
            { t -> t.operation('outer', { OperationDef<Entity, OrderCtx> c ->
                c.run('charge')
            }) })

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains("'charge'")
        e.message.contains('mapper')
    }

    def 'mapper P type incompatible with caller context is rejected at build'() {
        when:
        build(
            { smd -> smd.step('charge', PaymentCtx, new ChargeStep())
                .mapper('wrong-parent', Number, PaymentCtx, { entity, Number n ->
                    def p = new PaymentCtx()
                    p.cents = n
                    return p
                } as ContextMapper<Object, Number, PaymentCtx>) },
            { t -> t.operation('outer', { OperationDef<Entity, OrderCtx> c ->
                c.run('charge', 'wrong-parent')
            }) })

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains('wrong-parent')
    }

    def 'a call-site mapper producing null is refused when the member declares a context'() {
        given:
        ContextMapper<Object, OrderCtx, PaymentCtx> toNothing = { entity, OrderCtx o -> null }
        def sm = build(
            { smd -> smd.step('charge', PaymentCtx, new ChargeStep()) },
            { t -> t.run('charge', toNothing) })
        def entity = new Entity('s1')

        when:
        def result = sm.entity(entity).transitionTo('s2', new OrderCtx(orderId: 'ord-4'))

        then: 'the boundary is named, and the member never started'
        !result.success
        result.error instanceof TransfluxContextException
        result.error.subjectId == 'charge'
        result.error.message.contains('produced null')
        result.executedPath.isEmpty()
        entity.trail.isEmpty()
    }

    def 'a call-site mapper may produce null for a member declared against Object'() {
        given:
        def seen = []
        ContextMapper<Object, OrderCtx, Object> toNothing = { entity, OrderCtx o -> null }
        def sm = build(
            { smd -> smd.step('ignores-context', { e, c, tr -> seen << c } as Step) },
            { t -> t.run('ignores-context', toNothing) })

        when:
        def result = sm.entity(new Entity('s1')).transitionTo('s2', new OrderCtx(orderId: 'ord-5'))

        then:
        result.success
        seen == [null]
    }

    def 'the mapping receives the entity beside the context'() {
        given:
        def sm = build(
            { smd -> smd.step('charge', PaymentCtx, new ChargeStep()) },
            { t -> t.run('charge', { Entity e, OrderCtx o -> new PaymentCtx(reference: e.state + '-' + o.orderId, cents: 1) }) })
        def entity = new Entity('s1')

        when:
        def result = sm.entity(entity).transitionTo('s2', new OrderCtx(orderId: 'ord-6'))

        then:
        result.success
        entity.trail == ['charge:s1-ord-6']
    }

    def "a write-back function writes the callee's results into the caller's context once it returned"() {
        given:
        def sm = build(
            { smd -> smd.step('charge', PaymentCtx, new ChargeStep()) },
            { t -> t.run('charge',
                         { e, OrderCtx o -> new PaymentCtx(reference: o.orderId, cents: 1) },
                         { OrderCtx o, PaymentCtx p -> o.chargeResult = p.result }) })
        def ctx = new OrderCtx(orderId: 'ord-7')

        when:
        def result = sm.entity(new Entity('s1')).transitionTo('s2', ctx)

        then: 'what the callee left on its own context arrived'
        result.success
        ctx.chargeResult == 'charged-ord-7-1'
    }

    def 'a caller with no context maps from the entity alone'() {
        given:
        def seen = []
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .step('charge', PaymentCtx, new ChargeStep())
            .state('s1')
            .transition('t', 's1', 's2', Void, { TransitionDef<Entity, Void> t ->
                t.run('charge', { Entity e, c -> seen << c; new PaymentCtx(reference: e.state, cents: 2) })
            })
            .state('s2')
        def entity = new Entity('s1')

        when:
        def result = smd.build().entity(entity).transitionTo('s2')

        then:
        result.success
        seen == [null]
        entity.trail == ['charge:s1']
    }

    def 'run with a #missing function is refused where it is written'() {
        when:
        build({ smd -> smd.step('charge', PaymentCtx, new ChargeStep()) }, configurer)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "$missing function cannot be null"

        where:
        missing      | configurer
        'Mapping'    | { t -> t.run('charge', null, { c, p -> }) }
        'Write-back' | { t -> t.run('charge', { x, c -> new PaymentCtx() }, null) }
    }

    private static StateMachine<Entity> build(Consumer<StateMachineDefImpl<Entity>> smdRegistrations,
                                              Consumer<TransitionDef<Entity, OrderCtx>> transitionConfigurer) {
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
        smdRegistrations.accept(smd)
        smd.state('s1')
            .transition('t', 's1', 's2', OrderCtx, transitionConfigurer)
            .state('s2')
        return smd.build()
    }
}
