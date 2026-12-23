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

package org.transflux.yaml;

import org.springframework.expression.Expression;
import org.transflux.core.action.ContextMapper;

import java.util.Map;
import java.util.Set;

/**
 * The mapping an event or data trigger's {@code input:} block declares: the context of the
 * transition the trigger fires, built from named values over the entity and, for an event trigger,
 * the event. Its context class is known when the trigger is read, so it is bound at once.
 */
final class TriggerMapping implements ContextMapper<Object, Object, Object> {

    private static final Set<String> EVENT_VARIABLES = Set.of("entity", "event");
    private static final Set<String> DATA_VARIABLES = Set.of("entity");

    private final Expressions expressions;
    private final String triggerId;
    private final Map<String, Expression> input;
    private final InputBinding binding;

    /**
     * Reads and binds the block; a malformed value, or one the context class cannot take, is refused
     * at its line.
     *
     * @param expressions parses and evaluates the values
     * @param triggerId the trigger's id
     * @param event whether the trigger is an event trigger, which binds {@code #event}
     * @param context the context class the block builds
     * @param block the {@code input:} block
     *
     * @throws DefinitionLoadException when a value is not valid or does not fit the context class
     */
    TriggerMapping(Expressions expressions, String triggerId, boolean event, Class<?> context, NodeMap block) {
        this.expressions = expressions;
        this.triggerId = triggerId;
        this.input = expressions.values(block, event ? EVENT_VARIABLES : DATA_VARIABLES);
        this.binding = InputBinding.of(context, block, input);
        binding.checkLiterals(expressions, block, input);
    }

    @Override
    public Object mapTo(Object entity, Object event) {
        return binding.build(expressions, input, expressions.triggerContext(entity, event), triggerId,
            "trigger '" + triggerId + "'");
    }
}
