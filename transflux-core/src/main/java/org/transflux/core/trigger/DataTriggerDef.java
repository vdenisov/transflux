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

import org.transflux.core.action.ContextMapper;
import org.transflux.core.condition.Condition;
import org.transflux.core.condition.Expression;
import org.transflux.core.exception.TransfluxValidationException;

import java.util.function.Predicate;

/**
 * Definition builder for a data trigger attached to a transition.
 * <p>
 * A data trigger gates on a single condition over the entity. When the host calls
 * {@code entity(e).processDataChange()}, the framework evaluates the gate of each data trigger
 * leaving the entity's current state and fires the first that holds, with the context its
 * {@link #mapping(ContextMapper) mapping} builds. The library performs no field watching and no
 * background evaluation — re-evaluation happens only on an explicit {@code processDataChange}
 * call.
 *
 * <p>The gate runs before any context exists, so it is a condition against none: a reference to a
 * condition registered against {@code Object} on the enclosing state machine, a {@link Condition}
 * over {@code Object}, a {@link Predicate} over the entity, or an {@link Expression}, in which
 * {@code #context} reads {@code null}. The gate is a <b>single</b> condition; re-declaring it
 * replaces the previous declaration. A condition is <b>required</b> — its absence is reported when
 * the state machine is built.
 *
 * <p>Data triggers are declared inside a transition's configurer through
 * {@code TransitionDef.dataTrigger(id, configurer)}. The configurer grants temporary write
 * access to this def; once it returns the def is inert and any further mutation throws
 * {@link TransfluxValidationException}.
 *
 * @param <T> the entity type managed by the enclosing state machine
 * @param <C> the context type of the transition this trigger fires
 */
public interface DataTriggerDef<T, C> {

    /**
     * Sets the gate to a reference to a condition already registered on the enclosing state machine
     * through {@link org.transflux.core.StateMachineDef#condition StateMachineDef.condition(...)},
     * against {@code Object}; the build refuses one registered against another context.
     *
     * @param registeredConditionId the registered condition id; never {@code null} or blank
     *
     * @return this trigger def for chaining
     *
     * @throws TransfluxValidationException if {@code registeredConditionId} is {@code null} or blank
     */
    DataTriggerDef<T, C> condition(String registeredConditionId);

    /**
     * Sets the gate to an expression, named by its text.
     *
     * @param expression the expression; never {@code null}
     *
     * @return this trigger def for chaining
     *
     * @throws TransfluxValidationException if {@code expression} is {@code null} or cannot be parsed
     */
    DataTriggerDef<T, C> condition(Expression expression);

    /**
     * Sets the gate to a {@link Condition} instance under the given id. It is handed a {@code null}
     * context.
     *
     * @param id the condition id; never {@code null} or blank
     * @param condition the condition instance; never {@code null}
     *
     * @return this trigger def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is {@code null}/blank or
     *         {@code condition} is {@code null}
     */
    DataTriggerDef<T, C> condition(String id, Condition<? super T, Object> condition);

    /**
     * Sets the gate to a {@link Predicate} over the entity under the given id.
     *
     * @param id the condition id; never {@code null} or blank
     * @param predicate the entity predicate; never {@code null}
     *
     * @return this trigger def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is {@code null}/blank or
     *         {@code predicate} is {@code null}
     */
    DataTriggerDef<T, C> condition(String id, Predicate<? super T> predicate);

    /**
     * Sets the gate to an expression under the given id.
     *
     * @param id the condition id; never {@code null} or blank
     * @param expression the expression; never {@code null}
     *
     * @return this trigger def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is {@code null} or blank, or
     *         {@code expression} is {@code null} or cannot be parsed
     */
    DataTriggerDef<T, C> condition(String id, Expression expression);

    /**
     * Sets how the context of the transition this trigger fires is built, from the entity, once
     * the gate has held; the mapping's second argument is always {@code null}, and {@code mapFrom}
     * is never called. Replaces any mapping previously set on this trigger.
     * <p>
     * A transition declaring a context other than {@code Object} or {@code Void} needs one, a
     * {@code Void} one refuses one, and without one an {@code Object} transition runs with
     * {@code null}; the build checks all three. For a transition declaring a context other than
     * {@code Object}, a result of {@code null} or of another type is a
     * {@code TransfluxContextException} naming this trigger, thrown from
     * {@code processDataChange} with nothing started.
     *
     * @param mapping builds the context from the entity; never {@code null}
     *
     * @return this trigger def for chaining
     *
     * @throws TransfluxValidationException if {@code mapping} is {@code null}
     */
    DataTriggerDef<T, C> mapping(ContextMapper<? super T, Object, ? extends C> mapping);
}
