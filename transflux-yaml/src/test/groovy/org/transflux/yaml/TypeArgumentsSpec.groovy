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

package org.transflux.yaml

import org.transflux.core.action.ContextMapper
import org.transflux.core.action.Step
import org.transflux.core.transition.Transition
import spock.lang.Specification

import java.util.function.Predicate

import static org.transflux.yaml.TypeArguments.Expected.exactly
import static org.transflux.yaml.TypeArguments.Expected.subOf
import static org.transflux.yaml.TypeArguments.Expected.superOf

class TypeArgumentsSpec extends Specification {

    def '#type.simpleName is #verdict'() {
        expect:
        TypeArguments.mismatch(type, Step, superOf(Order), exactly(Billing)) == problem

        where:
        type               | verdict                                 || problem
        DirectStep         | 'accepted'                              || null
        InheritedStep      | 'accepted through its superclass'       || null
        TraitStep          | 'accepted: its entity is a supertype'   || null
        InterfaceStep      | 'accepted through an interface'         || null
        DeepStep           | 'accepted through two generic levels'   || null
        RawGenericStep     | 'left to the runtime check'             || null
        SubtypeStep        | 'refused: its entity is a subtype'      || "class ${SubtypeStep.name} declares Step's T as ${SpecialOrder.name}, where this position needs ${Order.name} or a supertype of it"
        WrongContextStep   | 'refused: its context is another class' || "class ${WrongContextStep.name} declares Step's C as ${Shipping.name}, where this position needs ${Billing.name}"
        ObjectContextStep  | 'refused: a context is invariant'       || "class ${ObjectContextStep.name} declares Step's C as java.lang.Object, where this position needs ${Billing.name}"
        WrongInterfaceStep | 'refused through an interface'          || "class ${WrongInterfaceStep.name} declares Step's C as ${Shipping.name}, where this position needs ${Billing.name}"
        DeepWrongStep      | 'refused through two generic levels'    || "class ${DeepWrongStep.name} declares Step's C as ${Shipping.name}, where this position needs ${Billing.name}"
    }

    def 'a parameterized argument is checked by its raw class'() {
        expect:
        TypeArguments.mismatch(ParameterizedStep, Step, superOf(Order), exactly(List)) == null
        TypeArguments.mismatch(ParameterizedStep, Step, superOf(Order), exactly(Collection)) != null
    }

    def 'a parameter the position leaves open is not checked'() {
        expect:
        TypeArguments.mismatch(WrongContextStep, Step, superOf(Order), null) == null
    }

    def 'both context parameters of a mapper are invariant'() {
        expect:
        TypeArguments.mismatch(BillingFromShipping, ContextMapper, null, exactly(Shipping), exactly(Billing)) == null
        TypeArguments.mismatch(BillingFromShipping, ContextMapper, null, exactly(Billing), exactly(Billing)) != null
    }

    def "a mapper's callee parameter takes the callee's context or a subtype of it"() {
        expect:
        TypeArguments.mismatch(BillingFromShipping, ContextMapper, null, null, subOf(Billing)) == null
        TypeArguments.mismatch(BillingFromShipping, ContextMapper, null, null, subOf(Object)) == null
        TypeArguments.mismatch(BillingFromShipping, ContextMapper, null, null, subOf(Shipping)) ==
            "class ${BillingFromShipping.name} declares ContextMapper's N as ${Billing.name}, where this position needs ${Shipping.name} or a subtype of it"
    }

    def 'a one-parameter position is checked the same way'() {
        expect:
        TypeArguments.mismatch(OrderPredicate, Predicate, superOf(SpecialOrder)) == null
        TypeArguments.mismatch(OrderPredicate, Predicate, superOf(Trackable)) != null
    }

    def 'an expectation list of the wrong length is a programming error'() {
        when:
        TypeArguments.mismatch(DirectStep, Step, superOf(Order))

        then:
        thrown(IllegalArgumentException)
    }

    static interface Trackable {
    }

    static class Order implements Trackable {
    }

    static class SpecialOrder extends Order {
    }

    static class Billing {
    }

    static class Shipping {
    }

    static class DirectStep implements Step<Order, Billing> {
        void execute(Order entity, Billing context, Transition transition) {
        }
    }

    static abstract class BaseStep<C> implements Step<Order, C> {
    }

    static class InheritedStep extends BaseStep<Billing> {
        void execute(Order entity, Billing context, Transition transition) {
        }
    }

    static interface BillingStep extends Step<Order, Billing> {
    }

    static class InterfaceStep implements BillingStep {
        void execute(Order entity, Billing context, Transition transition) {
        }
    }

    static interface ShippingStep extends Step<Order, Shipping> {
    }

    static class WrongInterfaceStep implements ShippingStep {
        void execute(Order entity, Shipping context, Transition transition) {
        }
    }

    static abstract class RenamingStep<X> extends BaseStep<X> {
    }

    static class DeepStep extends RenamingStep<Billing> {
        void execute(Order entity, Billing context, Transition transition) {
        }
    }

    static class DeepWrongStep extends RenamingStep<Shipping> {
        void execute(Order entity, Shipping context, Transition transition) {
        }
    }

    static class TraitStep implements Step<Trackable, Billing> {
        void execute(Trackable entity, Billing context, Transition transition) {
        }
    }

    static class RawGenericStep<T, C> implements Step<T, C> {
        void execute(T entity, C context, Transition transition) {
        }
    }

    static class ParameterizedStep implements Step<Order, List<String>> {
        void execute(Order entity, List<String> context, Transition transition) {
        }
    }

    static class SubtypeStep implements Step<SpecialOrder, Billing> {
        void execute(SpecialOrder entity, Billing context, Transition transition) {
        }
    }

    static class WrongContextStep implements Step<Order, Shipping> {
        void execute(Order entity, Shipping context, Transition transition) {
        }
    }

    static class ObjectContextStep implements Step<Order, Object> {
        void execute(Order entity, Object context, Transition transition) {
        }
    }

    static class BillingFromShipping implements ContextMapper<Object, Shipping, Billing> {
        Billing mapTo(Object entity, Shipping parent) {
            return new Billing()
        }
    }

    static class OrderPredicate implements Predicate<Order> {
        boolean test(Order order) {
            return true
        }
    }
}
