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

import org.transflux.core.action.ContextMapper;
import org.transflux.core.condition.Expression;
import org.transflux.core.exception.TransfluxValidationException;
import org.transflux.core.trigger.EventTriggerDef;

import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.function.Function;

import static org.transflux.core.Preconditions.requireNotBlank;
import static org.transflux.core.Preconditions.requireNotNull;
import static org.transflux.core.impl.ValidationUtils.warnIfSet;


/**
 * Default {@link EventTriggerDef} implementation.
 * <p>
 * Captures the listened-for event id, the optional payload filter and the optional mapping during
 * configuration, then resolves them into a runtime {@link EventTriggerImpl} at build time through
 * {@link #buildBound(Map, SpelConditionEvaluator)}. The event id is mandatory; its absence is
 * reported when that runs.
 *
 * @param <T> the entity type the surrounding state machine manages
 * @param <C> the host-supplied context type carried through transition execution
 */
final class EventTriggerDefImpl<T, C> extends TriggerDefImpl<T, C>
    implements EventTriggerDef<T, C> {

    private String eventId;
    private Function<SpelConditionEvaluator, EventFilter<T>> filterSource;

    EventTriggerDefImpl(String id, TransitionDefImpl<T, C> owner) {
        super(id, "event trigger", owner);
    }

    EventTriggerDefImpl(String id, Class<C> contextType) {
        super(id, "event trigger", contextType);
    }

    @Override
    public EventTriggerDef<T, C> withEventId(String eventId) {
        requireConfigurerActive("withEventId");
        requireNotBlank(eventId, "Event ID");
        warnIfSet(this.eventId, eventId, "Event ID", Loggers.BUILD_VALIDATION);
        this.eventId = eventId;
        return this;
    }

    @Override
    public EventTriggerDef<T, C> filter(BiPredicate<? super T, Object> filter) {
        requireConfigurerActive("filter");
        requireNotNull(filter, "Filter");
        return setFilter(evaluator -> filter::test);
    }

    @Override
    public EventTriggerDef<T, C> filter(Predicate<Object> filter) {
        requireConfigurerActive("filter");
        requireNotNull(filter, "Filter");
        return setFilter(evaluator -> (entity, eventData) -> filter.test(eventData));
    }

    @Override
    public EventTriggerDef<T, C> filter(Expression expression) {
        requireConfigurerActive("filter");
        requireNotNull(expression, "Expression");
        String text = expression.text();
        SpelGate.validate(text);
        return setFilter(evaluator -> evaluator.eventFilter(text));
    }

    @Override
    public EventTriggerDef<T, C> mapping(ContextMapper<? super T, Object, ? extends C> mapping) {
        setMapping(mapping);
        return this;
    }

    /**
     * Returns the event this trigger fires on.
     *
     * @return the event id, or {@code null} when none was declared yet
     */
    String getEventId() {
        return eventId;
    }

    @Override
    boolean suppliesContext() {
        return true;
    }

    @Override
    List<ConditionDescriptor> conditionDescriptors() {
        return List.of();
    }

    /**
     * Resolves this trigger's event id, filter and mapping into a runtime {@link EventTriggerImpl}.
     *
     * @param registry unused: an event trigger carries no condition to resolve
     * @param evaluator the evaluator its expressions bind through
     *
     * @return the runtime trigger
     *
     * @throws TransfluxValidationException if no event id was declared
     */
    @Override
    EventTriggerImpl<T> buildBound(Map<String, BoundCondition<T, C>> registry, SpelConditionEvaluator evaluator) {
        if (eventId == null) {
            throw new TransfluxValidationException(
                "Event trigger '" + getId() + "' declares no event id; call withEventId(...) in its configurer");
        }
        EventFilter<T> resolved = resolveFilter(evaluator);
        return new EventTriggerImpl<>(getId(), eventId, resolved, mapping());
    }

    /**
     * Realizes the declared filter. A trigger with no declared filter fires on every published
     * event of its id.
     *
     * @param evaluator the evaluator an expression filter binds through
     *
     * @return the resolved filter, never {@code null}
     */
    private EventFilter<T> resolveFilter(SpelConditionEvaluator evaluator) {
        if (filterSource == null) {
            return (entity, eventData) -> true;
        }
        return filterSource.apply(evaluator);
    }

    private EventTriggerDef<T, C> setFilter(Function<SpelConditionEvaluator, EventFilter<T>> incoming) {
        warnIfSet(filterSource != null, "Filter", defLabel(), Loggers.BUILD_VALIDATION);
        this.filterSource = incoming;
        return this;
    }
}
