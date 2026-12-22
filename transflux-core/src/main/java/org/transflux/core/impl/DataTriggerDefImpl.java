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
import org.transflux.core.condition.Condition;
import org.transflux.core.condition.Expression;
import org.transflux.core.exception.TransfluxValidationException;
import org.transflux.core.trigger.DataTriggerDef;

import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import static org.transflux.core.Preconditions.requireNotNull;


/**
 * Default {@link DataTriggerDef} implementation.
 * <p>
 * Captures the trigger's single gate descriptor, typed against no context, and its optional mapping
 * during configuration, then resolves them into a runtime {@link DataTriggerImpl} at build time
 * through {@link #buildBound(Map, SpelConditionEvaluator)}. A gate condition is mandatory; its
 * absence is reported when that runs.
 *
 * @param <T> the entity type the surrounding state machine manages
 * @param <C> the context type of the transition this trigger fires
 */
final class DataTriggerDefImpl<T, C> extends TriggerDefImpl<T, C>
    implements DataTriggerDef<T, C> {

    private final ConditionDescriptorSink<T, Object, DataTriggerDef<T, C>> gate =
        new ConditionDescriptorSink<>(this, this, "condition", Loggers.BUILD_VALIDATION);

    DataTriggerDefImpl(String id, TransitionDefImpl<T, C> owner) {
        super(id, "data trigger", owner);
    }

    DataTriggerDefImpl(String id, Class<C> contextType) {
        super(id, "data trigger", contextType);
    }

    @Override
    public DataTriggerDef<T, C> condition(String registeredConditionId) {
        return gate.ref(registeredConditionId);
    }

    @Override
    public DataTriggerDef<T, C> condition(Expression expression) {
        return gate.expression(expression);
    }

    @Override
    public DataTriggerDef<T, C> condition(String id, Condition<? super T, Object> condition) {
        return gate.instanceBased(id, condition);
    }

    @Override
    public DataTriggerDef<T, C> condition(String id, Predicate<? super T> predicate) {
        return gate.predicate(id, predicate);
    }

    @Override
    public DataTriggerDef<T, C> condition(String id, Expression expression) {
        return gate.expression(id, expression);
    }

    @Override
    public DataTriggerDef<T, C> mapping(ContextMapper<? super T, Object, ? extends C> mapping) {
        setMapping(mapping);
        return this;
    }

    @Override
    boolean suppliesContext() {
        return true;
    }

    @Override
    Class<?> conditionContext(Class<?> runsAgainst) {
        return null;
    }

    @Override
    List<ConditionDescriptor> conditionDescriptors() {
        ConditionDescriptor descriptor = gate.descriptor();
        return descriptor == null ? List.of() : List.of(descriptor);
    }

    @Override
    String conditionRole() {
        return "gate condition";
    }

    /**
     * Resolves this trigger's gate descriptor and mapping into a runtime {@link DataTriggerImpl}.
     *
     * @param registry the state machine's resolved condition registry, keyed by id
     * @param evaluator the evaluator its expressions bind through
     *
     * @return the runtime trigger
     *
     * @throws TransfluxValidationException if no gate condition was declared or the descriptor
     *         cannot be resolved
     */
    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    DataTriggerImpl<T> buildBound(Map<String, BoundCondition<T, C>> registry, SpelConditionEvaluator evaluator) {
        requireNotNull(registry, "Condition registry");
        ConditionDescriptor descriptor = gate.descriptor();
        if (descriptor == null) {
            throw new TransfluxValidationException(
                "Data trigger '" + getId() + "' declares no condition; call condition(...) in its configurer");
        }
        // A reference reaches only conditions registered against Object, which the build checked.
        BoundCondition<T, Object> bound =
            ConditionResolver.resolve(descriptor, (Map<String, BoundCondition<T, Object>>) (Map) registry, evaluator);
        return new DataTriggerImpl<>(getId(), bound, mapping());
    }
}
