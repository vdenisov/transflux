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

import org.transflux.core.condition.Expression;
import org.transflux.core.exception.TransfluxValidationException;

import java.util.function.BiPredicate;
import java.util.function.Predicate;

/**
 * Definition builder for an event trigger attached to a transition.
 * <p>
 * An event trigger names the event id it listens for and, optionally, a filter that further gates
 * firing against the event payload. When the host calls
 * {@code entity(e).processEvent(eventId, eventData)}, the framework selects the triggers whose
 * {@link #onEvent(String) event id} equals the published id, evaluates each candidate's filter, and
 * fires the first eligible match.
 *
 * <p>The filter receives the published payload as its first argument and the entity as its second.
 * Three forms are offered: a {@link BiPredicate} over {@code (eventData, entity)}, an entity-blind
 * {@link Predicate} over {@code eventData}, and an {@link Expression}. In a SpEL expression the
 * entity is the expression root (and is bound as {@code #entity} for passing it whole),
 * the payload is bound as {@code #event}, and the host-supplied context (if any) is bound as
 * {@code #context}. A trigger declared with no filter
 * fires on every published event of its id.
 *
 * <p>Event triggers are declared inside a transition's configurer through
 * {@code TransitionDef.eventTrigger(id, configurer)}. The configurer grants temporary write
 * access to this def; once it returns the def is inert and any further mutation throws
 * {@link TransfluxValidationException}. The event id is mandatory and its absence is reported when
 * the state machine is built.
 *
 * @param <T> the entity type managed by the enclosing state machine
 * @param <C> the host-supplied context type carried through transition execution
 */
public interface EventTriggerDef<T, C> {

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
     * Declares the id of the event this trigger listens for.
     *
     * @param eventId the event id; never {@code null} or blank
     *
     * @return this trigger def for chaining
     *
     * @throws TransfluxValidationException if {@code eventId} is {@code null} or blank
     */
    EventTriggerDef<T, C> onEvent(String eventId);

    /**
     * Sets a filter over {@code (eventData, entity)} that further gates firing once the event id
     * matches. Replaces any filter previously set on this trigger.
     *
     * @param filter the filter; never {@code null}
     *
     * @return this trigger def for chaining
     *
     * @throws TransfluxValidationException if {@code filter} is {@code null}
     */
    EventTriggerDef<T, C> filter(BiPredicate<Object, ? super T> filter);

    /**
     * Convenience overload of {@link #filter(BiPredicate)} accepting an entity-blind
     * {@link Predicate} over the event payload; the entity is ignored at evaluation time.
     *
     * @param filter the payload predicate; never {@code null}
     *
     * @return this trigger def for chaining
     *
     * @throws TransfluxValidationException if {@code filter} is {@code null}
     */
    EventTriggerDef<T, C> filter(Predicate<Object> filter);

    /**
     * Sets a filter written as an expression. The entity is the expression root and is also bound
     * as {@code #entity}, the event payload is bound as {@code #event}, and the host-supplied
     * context (if any) is bound as {@code #context}. The expression must evaluate to a boolean.
     * Replaces any filter previously set on this trigger.
     *
     * @param expression the expression; never {@code null}
     *
     * @return this trigger def for chaining
     *
     * @throws TransfluxValidationException if {@code expression} is {@code null} or cannot be parsed
     */
    EventTriggerDef<T, C> filter(Expression expression);
}
