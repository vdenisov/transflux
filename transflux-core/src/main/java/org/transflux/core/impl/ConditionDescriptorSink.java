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

package org.transflux.core.impl;

import org.slf4j.Logger;
import org.transflux.core.condition.Condition;
import org.transflux.core.condition.Expression;
import org.transflux.core.exception.TransfluxValidationException;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

import static org.transflux.core.Preconditions.requireNotBlank;
import static org.transflux.core.Preconditions.requireNotNull;
import static org.transflux.core.impl.ValidationUtils.warnIfSet;

/**
 * Shared implementation and storage for the condition-descriptor overload family that every
 * condition-bearing def exposes — transition pre- and post-conditions, manual-trigger
 * pre-conditions, data-trigger gates, and choice branches.
 * <p>
 * The family is seven {@code (String id, ...)} overloads covering the authoring forms of
 * {@link ConditionDescriptor}. Each owning def declares one sink per condition slot and
 * implements its public methods as one-line delegates, so validation order, argument labels,
 * and the configurer guard are written once.
 * <p>
 * A sink also owns the descriptors it collects. A multi-descriptor slot appends in declaration
 * order; a single-descriptor slot keeps the last write and warns on replacement.
 *
 * @param <T> the entity type the surrounding state machine manages
 * @param <C> the host-supplied context type carried through transition execution
 * @param <D> the def interface returned by every overload, for fluent chaining
 */
final class ConditionDescriptorSink<T, C, D> {

    private final ConfigurableDefImpl owner;
    private final D self;
    private final String dslMethod;
    private final Logger log;

    private final List<ConditionDescriptor> descriptors = new ArrayList<>();

    /**
     * Creates a multi-descriptor sink that appends in declaration order.
     *
     * @param owner the def whose configurer guard gates every mutation
     * @param self the value returned by every overload
     * @param dslMethod the DSL method name, surfaced by the configurer guard
     */
    ConditionDescriptorSink(ConfigurableDefImpl owner, D self, String dslMethod) {
        this(owner, self, dslMethod, null);
    }

    /**
     * Creates a sink for a slot that holds a single descriptor, keeping the last write and warning
     * on replacement. A {@code null} logger selects multi-descriptor semantics instead.
     *
     * @param owner the def whose configurer guard gates every mutation
     * @param self the value returned by every overload
     * @param dslMethod the DSL method name, surfaced by the configurer guard
     * @param log the logger the override warning is emitted on
     */
    ConditionDescriptorSink(ConfigurableDefImpl owner, D self, String dslMethod, Logger log) {
        this.owner = owner;
        this.self = self;
        this.dslMethod = dslMethod;
        this.log = log;
    }

    D ref(String registeredConditionId) {
        owner.requireConfigurerActive(dslMethod);
        requireNotBlank(registeredConditionId, "Registered condition ID");
        return store(new ConditionDescriptor.Reference(registeredConditionId));
    }

    /**
     * Records an id-less expression descriptor, bound under its text. It takes part in no id check,
     * so one expression may repeat in a list: the two are one condition written twice.
     *
     * @param expression the expression
     *
     * @return the owning def, for chaining
     */
    D expression(Expression expression) {
        owner.requireConfigurerActive(dslMethod);
        requireNotNull(expression, "Expression");
        SpelGate.validate(expression.text());
        return store(new ConditionDescriptor.ExpressionBased(null, expression.text()));
    }

    D instanceBased(String id, Condition<? super T, ? super C> condition) {
        owner.requireConfigurerActive(dslMethod);
        requireNotBlank(id, "Condition ID");
        requireNotNull(condition, "Condition");
        return store(new ConditionDescriptor.InstanceBased(id, condition));
    }

    D predicate(String id, BiPredicate<? super T, ? super C> predicate) {
        owner.requireConfigurerActive(dslMethod);
        requireNotBlank(id, "Condition ID");
        requireNotNull(predicate, "Predicate");
        return store(new ConditionDescriptor.PredicateBased(id, predicate));
    }

    D predicate(String id, Predicate<? super T> predicate) {
        owner.requireConfigurerActive(dslMethod);
        requireNotBlank(id, "Condition ID");
        requireNotNull(predicate, "Predicate");
        BiPredicate<T, C> adapted = (entity, context) -> predicate.test(entity);
        return store(new ConditionDescriptor.PredicateBased(id, adapted));
    }

    D expression(String id, Expression expression) {
        owner.requireConfigurerActive(dslMethod);
        requireNotBlank(id, "Condition ID");
        requireNotNull(expression, "Expression");
        SpelGate.validate(expression.text());
        return store(new ConditionDescriptor.ExpressionBased(id, expression.text()));
    }

    /**
     * Returns the collected descriptors in declaration order.
     *
     * @return an unmodifiable view of the collected descriptors
     */
    List<ConditionDescriptor> descriptors() {
        return Collections.unmodifiableList(descriptors);
    }

    /**
     * Returns the descriptor held by a single-descriptor slot.
     *
     * @return the collected descriptor, or {@code null} when none was declared
     */
    ConditionDescriptor descriptor() {
        return descriptors.isEmpty() ? null : descriptors.get(0);
    }

    private D store(ConditionDescriptor descriptor) {
        if (log != null) {
            ConditionDescriptor current = descriptor();
            warnIfSet(current == null ? null : describe(current), describe(descriptor),
                      "Condition on " + owner.positionLabel(), log);
            descriptors.clear();
        } else {
            requireIdFree(descriptor);
        }
        descriptors.add(descriptor);
        return self;
    }

    /**
     * Refuses an id this list already holds where either holder declares a condition: a condition
     * declared in place claims nothing beyond its list, and its list is what names it - the role
     * a failure reports. Two references to one registration are one condition named twice.
     */
    private void requireIdFree(ConditionDescriptor descriptor) {
        if (descriptor.id() == null) {
            return;
        }
        boolean declares = !(descriptor instanceof ConditionDescriptor.Reference);
        for (ConditionDescriptor existing : descriptors) {
            if (descriptor.id().equals(existing.id())
                    && (declares || !(existing instanceof ConditionDescriptor.Reference))) {
                throw new TransfluxValidationException("Condition id '" + descriptor.id()
                    + "' appears twice among the " + dslMethod + " conditions of " + owner.positionLabel()
                    + "; a condition declared in place is named by its list, so give one of them another id");
            }
        }
    }

    /**
     * Summarises a descriptor as its form and name. A descriptor's own {@code toString()} renders
     * the whole record - a held condition instance or a predicate lambda's identity - which the
     * override warning would carry into the host's log.
     */
    private static String describe(ConditionDescriptor descriptor) {
        String name = descriptor instanceof ConditionDescriptor.ExpressionBased expression
            ? expression.name() : descriptor.id();
        return descriptor.getClass().getSimpleName() + "[id=" + name + "]";
    }
}
