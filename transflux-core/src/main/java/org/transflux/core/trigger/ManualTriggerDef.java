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

package org.transflux.core.trigger;

import org.transflux.core.condition.Condition;
import org.transflux.core.condition.Expression;
import org.transflux.core.exception.TransfluxValidationException;

import java.util.function.BiPredicate;
import java.util.function.Predicate;

/**
 * Definition builder for a manual trigger attached to a transition.
 * <p>
 * A manual trigger is an optional handle on a transition. Beyond a discoverable id, it carries
 * its own pre-conditions, distinct from the transition's defaults. When the trigger is invoked
 * through {@code entity(e).fire(triggerId)}, the transition's own pre-conditions are evaluated
 * first, then the trigger's, in declaration order; the first failure aborts the transition.
 *
 * <p>Manual triggers are declared inside a transition's configurer through
 * {@code TransitionDef.manualTrigger(id, configurer)}. The configurer grants temporary write
 * access to this def; once it returns, the def is inert and any further mutation throws
 * {@link TransfluxValidationException}.
 *
 * <p>The pre-condition overloads mirror the transition's: the single-argument
 * {@code preCondition(String registeredConditionId)} form references a condition registered on
 * the enclosing state machine, while the remaining overloads declare a {@link Condition} instance,
 * {@link Predicate} or {@link Expression} in place, under an id; an expression may omit its id and
 * is then named by its text.
 *
 * @param <T> the entity type managed by the enclosing state machine
 * @param <C> the host-supplied context type carried through transition execution
 */
public interface ManualTriggerDef<T, C> {

    /**
     * Returns the unique identifier of this trigger.
     *
     * @return the trigger id; never {@code null} or blank
     */
    String getId();

    /**
     * Returns the context class carried by the enclosing transition.
     *
     * @return the context class; never {@code null}
     */
    Class<C> getContextType();

    /**
     * Appends a pre-condition that references a condition already registered on the enclosing
     * state machine through {@link org.transflux.core.StateMachineDef#condition StateMachineDef.condition(...)}.
     *
     * @param registeredConditionId the registered condition id; never {@code null} or blank
     *
     * @return this trigger def for chaining
     *
     * @throws TransfluxValidationException if {@code registeredConditionId} is {@code null} or blank
     */
    ManualTriggerDef<T, C> preCondition(String registeredConditionId);

    /**
     * Appends a pre-condition built from an expression, named by its text.
     *
     * @param expression the expression; never {@code null}
     *
     * @return this trigger def for chaining
     *
     * @throws TransfluxValidationException if {@code expression} is {@code null} or cannot be parsed
     */
    ManualTriggerDef<T, C> preCondition(Expression expression);

    /**
     * Appends a pre-condition built from a {@link Condition} instance under the given id.
     *
     * @param id the condition id; never {@code null} or blank
     * @param condition the condition instance; never {@code null}
     *
     * @return this trigger def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is {@code null}/blank or
     *         {@code condition} is {@code null}
     */
    ManualTriggerDef<T, C> preCondition(String id, Condition<? super T, C> condition);

    /**
     * Appends a pre-condition built from a {@link BiPredicate} over {@code (entity, context)}
     * under the given id. The predicate is adapted into a {@link Condition} that ignores the
     * transition view.
     *
     * @param id the condition id; never {@code null} or blank
     * @param predicate the predicate; never {@code null}
     *
     * @return this trigger def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is {@code null}/blank or
     *         {@code predicate} is {@code null}
     */
    ManualTriggerDef<T, C> preCondition(String id, BiPredicate<? super T, C> predicate);

    /**
     * Convenience overload of {@link #preCondition(String, BiPredicate)} accepting an entity-only
     * {@link Predicate}; the context is ignored at evaluation time.
     *
     * @param id the condition id; never {@code null} or blank
     * @param predicate the entity predicate; never {@code null}
     *
     * @return this trigger def for chaining
     */
    ManualTriggerDef<T, C> preCondition(String id, Predicate<? super T> predicate);

    /**
     * Appends a pre-condition built from an expression under the given id.
     *
     * @param id the condition id; never {@code null} or blank
     * @param expression the expression; never {@code null}
     *
     * @return this trigger def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is {@code null} or blank, or
     *         {@code expression} is {@code null} or cannot be parsed
     */
    ManualTriggerDef<T, C> preCondition(String id, Expression expression);

}
