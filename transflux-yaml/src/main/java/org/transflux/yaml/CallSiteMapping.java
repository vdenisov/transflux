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
import org.springframework.expression.common.LiteralExpression;
import org.springframework.expression.spel.support.StandardEvaluationContext;
import org.transflux.core.action.ContextMapper;
import org.transflux.core.exception.TransfluxContextException;
import org.transflux.yaml.InputBinding.Property;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * The mapping a {@code run:} entry's {@code input:} and {@code output:} blocks declare: the callee's
 * context built from named values, and named values written back into the caller's once the callee
 * returned. It is handed to the definition as the entry is read, and bound once the load has read
 * every registration, since the callee's context type may be declared after the entry or in an import.
 */
final class CallSiteMapping implements ContextMapper<Object, Object, Object> {

    private static final Set<String> INPUT_VARIABLES = Set.of("entity", "context");
    private static final Set<String> OUTPUT_VARIABLES = Set.of("result", "context");

    private final Expressions expressions;
    private final String actionId;
    private final Class<?> callerContext;
    // The document's nodes, needed until bind attributes a refusal; dropped then, so a built machine keeps no tree.
    private NodeMap within;
    private NodeMap inputBlock;
    private NodeMap outputBlock;
    private final Map<String, Expression> input;
    private final Map<String, Expression> output;

    private InputBinding binding;
    private Map<String, Property> outputProperties;
    // Where the caller's context type is unknown until a call; a ClassValue leaves each type collectable.
    private final ClassValue<Map<String, Property>> resolvedOutputs = new ClassValue<>() {
        @Override
        protected Map<String, Property> computeValue(Class<?> type) {
            return resolveOutputs(type);
        }
    };

    /**
     * Reads the blocks; their values are parsed here, so a malformed one is refused at its line.
     *
     * @param expressions parses and evaluates the values
     * @param within the {@code run:} entry
     * @param actionId the callee's id
     * @param callerContext the context of the list the entry sits in
     * @param inputBlock the {@code input:} block
     * @param outputBlock the {@code output:} block, or {@code null}
     *
     * @throws DefinitionLoadException when a value is not valid
     */
    CallSiteMapping(Expressions expressions, NodeMap within, String actionId, Class<?> callerContext, NodeMap inputBlock,
                    NodeMap outputBlock) {
        this.expressions = expressions;
        this.within = within;
        this.actionId = actionId;
        this.callerContext = callerContext;
        this.inputBlock = inputBlock;
        this.outputBlock = outputBlock;
        this.input = values(inputBlock, INPUT_VARIABLES);
        this.output = outputBlock == null ? Map.of() : values(outputBlock, OUTPUT_VARIABLES);
    }

    /**
     * Binds the mapping to the callee's registered context type, and the write-back to the caller's.
     *
     * @param registeredContexts the context each action a loaded document registers declared, {@code null}
     *                           for none
     *
     * @throws DefinitionLoadException when the callee's context type is unknown, or a block does not fit
     */
    void bind(Map<String, Class<?>> registeredContexts) {
        if (!registeredContexts.containsKey(actionId)) {
            throw within.error(within.requiredNode("run"), "'input' builds the context of a registered action, and no"
                + " document this load read registers '" + actionId + "'; name a 'mapper' class instead");
        }
        Class<?> type = registeredContexts.get(actionId);
        if (type == null) {
            throw within.error(within.requiredNode("run"), "'input' builds the context action '" + actionId
                + "' is registered with, and it is registered with none; declare its context, or name a 'mapper' class");
        }
        binding = InputBinding.of(type, inputBlock, input);
        binding.targets().forEach((key, target) -> checkLiteral(inputBlock, key, input.get(key), target));
        if (outputBlock != null) {
            if (callerContext == Object.class) {
                Loggers.YAML_BINDING.warn("Output keys not checked, the caller declares no context, actionId={}", actionId);
            } else {
                outputProperties = InputBinding.writable(callerContext, outputBlock, output);
                outputProperties.forEach((key, property) -> checkLiteral(outputBlock, key, output.get(key), property.type()));
            }
        }
        Loggers.YAML_BINDING.debug("Input bound, actionId={}, contextType={}", actionId, type.getName());
        within = null;
        inputBlock = null;
        outputBlock = null;
    }

    @Override
    public Object mapTo(Object entity, Object context) {
        StandardEvaluationContext evaluation = expressions.inputContext(entity, context);
        return binding.build((key, type) -> {
            Object value = expressions.evaluate(input.get(key), key, evaluation, type);
            if (value == null && type.isPrimitive()) {
                throw new TransfluxContextException(actionId, "'input' of action '" + actionId + "' gives '" + key
                    + "' null, whose type is the primitive " + type.getName());
            }
            return value;
        });
    }

    @Override
    public void mapFrom(Object context, Object result) {
        if (output.isEmpty()) {
            return;
        }
        if (context == null) {
            throw new TransfluxContextException(actionId, "'output' of action '" + actionId
                + "' has no context to write into: the caller's context is null");
        }
        Map<String, Property> properties = outputProperties != null ? outputProperties : resolvedOutputs.get(context.getClass());
        StandardEvaluationContext evaluation = expressions.outputContext(context, result);
        for (Map.Entry<String, Expression> value : output.entrySet()) {
            Property property = properties.get(value.getKey());
            Object written = expressions.evaluate(value.getValue(), value.getKey(), evaluation, property.type());
            if (written == null && property.type().isPrimitive()) {
                throw new TransfluxContextException(actionId, "'output' of action '" + actionId + "' writes null into '"
                    + value.getKey() + "', whose type is the primitive " + property.type().getName());
            }
            property.write(context, written);
        }
    }

    private Map<String, Property> resolveOutputs(Class<?> type) {
        Map<String, Property> properties = new LinkedHashMap<>();
        for (String key : output.keySet()) {
            Property.Lookup lookup;
            try {
                lookup = Property.lookup(type, key, "");
            } catch (LinkageError e) {
                throw new TransfluxContextException(actionId, "'output' of action '" + actionId + "' writes into "
                    + type.getName() + ", which mentions a class that cannot be loaded (" + e.getMessage() + ")");
            }
            if (lookup.property() == null) {
                throw new TransfluxContextException(actionId, "'output' of action '" + actionId + "' writes '" + key
                    + "', which " + lookup.problem());
            }
            properties.put(key, lookup.property());
        }
        return properties;
    }

    // Converted at load so a misspelt literal is refused at its line; each call converts afresh, as the result may be mutable.
    private void checkLiteral(NodeMap block, String key, Expression value, Class<?> target) {
        if (!(value instanceof LiteralExpression literal)) {
            return;
        }
        try {
            expressions.evaluate(literal, key, expressions.inputContext(null, null), target);
        } catch (RuntimeException e) {
            throw block.error(block.valueNode(key), "'" + key + "' cannot be read as " + target.getName() + ": "
                + (e.getCause() != null ? e.getCause() : e).getClass().getName());
        }
    }

    private Map<String, Expression> values(NodeMap block, Set<String> variables) {
        Map<String, Expression> values = new LinkedHashMap<>();
        for (String key : block.keys()) {
            values.put(key, expressions.value(block, key, variables));
        }
        return values;
    }
}
