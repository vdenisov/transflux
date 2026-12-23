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

import org.springframework.core.convert.TypeDescriptor;
import org.springframework.expression.AccessException;
import org.springframework.expression.BeanResolver;
import org.springframework.expression.EvaluationException;
import org.springframework.expression.Expression;
import org.springframework.expression.ExpressionInvocationTargetException;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.common.LiteralExpression;
import org.springframework.expression.spel.SpelNode;
import org.springframework.expression.spel.ast.VariableReference;
import org.springframework.expression.spel.standard.SpelExpression;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.StandardEvaluationContext;
import org.springframework.expression.spel.support.StandardTypeLocator;
import org.transflux.core.exception.TransfluxValidationException;
import org.transflux.core.state.StateApplier;
import org.transflux.core.state.StateResolver;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.Tag;

import java.lang.reflect.InvocationTargetException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * The expressions a document writes where the Java DSL takes a lambda: the state resolver and
 * applier, the values of a {@code run:} entry's {@code input:} and {@code output:}, and those of an
 * event or data trigger's {@code input:}. Each is parsed when
 * it is read, so a malformed one is refused at its line; conditions and event filters are not here,
 * since the definition they are handed to parses them itself. One instance serves one load, and
 * resolves {@code T(...)} type references through the loader's class loader, whichever thread evaluates.
 */
final class Expressions {

    private static final ExpressionParser PARSER = new SpelExpressionParser();
    private static final String KEY = "spel";

    private final StandardEvaluationContext prototype = new StandardEvaluationContext();

    /**
     * @param classLoader the class loader type references in the expressions resolve through
     * @param beanResolver what {@code @name} resolves through, or {@code null} for none
     */
    Expressions(ClassLoader classLoader, Function<? super String, ?> beanResolver) {
        prototype.setTypeLocator(new StandardTypeLocator(classLoader));
        if (beanResolver != null) {
            prototype.setBeanResolver(beans(beanResolver));
        }
        // Filled lazily, some into plain fields: fill them here, as the prototype is shared across threads.
        prototype.getPropertyAccessors();
        prototype.getConstructorResolvers();
        prototype.getMethodResolvers();
        prototype.getIndexAccessors();
        prototype.getTypeConverter();
    }

    /**
     * Reads one value of an {@code input:} or {@code output:} block: an expression when it starts
     * with {@code #} or {@code @}, any other scalar a literal, converted to the type it is written into.
     *
     * @param block the block
     * @param key the value's key
     * @param variables the variables bound where the value is evaluated, beside {@code #this} and {@code #root}
     *
     * @return the value, or {@code null} for one written as null
     *
     * @throws DefinitionLoadException when the value is empty or not a scalar, or the expression
     *         does not parse or names a variable not bound there
     */
    Expression value(NodeMap block, String key, Set<String> variables) {
        Node node = block.valueNode(key);
        if (!(node instanceof ScalarNode scalar)) {
            throw block.error(node, "'" + key + "' takes one value; a list or a mapping is not one");
        }
        if (Tag.NULL.equals(scalar.getTag())) {
            // An unquoted expression starts with '#', which YAML reads as a comment, leaving nothing.
            if (scalar.getValue().isEmpty()) {
                throw block.error(block.keyNode(key), "'" + key + "' has no value; write null for none, and quote an"
                    + " expression, since an unquoted '#' starts a comment");
            }
            return null;
        }
        String text = scalar.getValue();
        if (!text.startsWith("#") && !text.startsWith("@")) {
            return new LiteralExpression(text);
        }
        Expression expression = parse(block, node, text);
        // An unbound variable evaluates to null, so a literal mistaken for one, such as '#ff0000', would pass silently.
        String unbound = unboundVariable(((SpelExpression) expression).getAST(), variables);
        if (unbound != null) {
            List<String> bound = variables.stream().sorted().map(variable -> "#" + variable).toList();
            String named = bound.size() == 1 ? bound.get(0) + " is"
                : String.join(", ", bound.subList(0, bound.size() - 1)) + " and " + bound.get(bound.size() - 1)
                    + " are";
            throw block.error(node, "'" + key + "' names " + unbound + ", which is not bound here; " + named
                + ", and text starting with '#' or '@' is always an expression");
        }
        return expression;
    }

    /**
     * Parses every value of an {@code input:} or {@code output:} block, so a malformed one is refused
     * at its line.
     *
     * @param block the block
     * @param variables the variables bound where the values are evaluated
     *
     * @return the values by key, in document order
     *
     * @throws DefinitionLoadException when a value is not valid
     */
    Map<String, Expression> values(NodeMap block, Set<String> variables) {
        Map<String, Expression> values = new LinkedHashMap<>();
        for (String key : block.keys()) {
            values.put(key, value(block, key, variables));
        }
        return values;
    }

    /**
     * Converts a literal value at load, so a misspelt one is refused at its line; each call converts
     * afresh, as the result may be mutable. An expression is left to its evaluation.
     *
     * @param block the block holding the value
     * @param key the value's key
     * @param value the parsed value
     * @param target the type it is written into
     *
     * @throws DefinitionLoadException when a literal cannot be read as {@code target}
     */
    void checkLiteral(NodeMap block, String key, Expression value, Class<?> target) {
        if (!(value instanceof LiteralExpression literal)) {
            return;
        }
        try {
            evaluate(literal, key, inputContext(null, null), target);
        } catch (RuntimeException e) {
            throw block.error(block.valueNode(key), "'" + key + "' cannot be read as " + target.getName() + ": "
                + (e.getCause() != null ? e.getCause() : e).getClass().getName());
        }
    }

    /**
     * @param entity the entity
     * @param context the caller's context
     *
     * @return the context an {@code input:} value is evaluated in: the entity as root, bound to
     *         {@code #entity}, and the caller's context bound to {@code #context}
     */
    StandardEvaluationContext inputContext(Object entity, Object context) {
        StandardEvaluationContext evaluation = entityContext(entity);
        evaluation.setVariable("context", context);
        return evaluation;
    }

    /**
     * @param entity the entity
     * @param event the event payload, or {@code null} for a data trigger
     *
     * @return the context a trigger's {@code input:} value is evaluated in: the entity as root,
     *         bound to {@code #entity}, and the event payload bound to {@code #event}
     */
    StandardEvaluationContext triggerContext(Object entity, Object event) {
        StandardEvaluationContext evaluation = entityContext(entity);
        evaluation.setVariable("event", event);
        return evaluation;
    }

    /**
     * @param context the caller's context
     * @param result the callee's context
     *
     * @return the context an {@code output:} value is evaluated in: the callee's context as root,
     *         bound to {@code #result}, and the caller's bound to {@code #context}
     */
    StandardEvaluationContext outputContext(Object context, Object result) {
        StandardEvaluationContext evaluation = context(result);
        evaluation.setVariable("result", result);
        evaluation.setVariable("context", context);
        return evaluation;
    }

    /**
     * Evaluates an {@code input:} or {@code output:} value, converting it to the type it is written into.
     *
     * @param value the value; {@code null} for one written as null
     * @param key the value's key, for the failure message
     * @param evaluation the evaluation context
     * @param type the type it is written into
     *
     * @return the converted value
     *
     * @throws TransfluxValidationException when the evaluation or the conversion fails
     */
    Object evaluate(Expression value, String key, StandardEvaluationContext evaluation, Class<?> type) {
        if (value == null) {
            return null;
        }
        try {
            // Untyped first, so a null reaches the caller, which names the primitive it cannot be written into.
            Object raw = value.getValue(evaluation);
            return raw == null ? null
                : evaluation.getTypeConverter().convertValue(raw, TypeDescriptor.forObject(raw), TypeDescriptor.valueOf(type));
        } catch (EvaluationException e) {
            rethrowHostFailure(e);
            // The type alone: a failure's message may carry the host values it was evaluated against.
            throw new TransfluxValidationException("Failed to evaluate '" + key + "' (" + value.getExpressionString()
                + ") as " + type.getName() + ": " + e.getClass().getName(), e);
        }
    }

    /**
     * Reads a state resolver expression, evaluated against the entity.
     *
     * @param map the mapping holding {@code spel}
     *
     * @return a resolver returning the expression's value as a state id: an enum contributes its
     *         {@code name()}, anything else its {@code toString()}, and {@code null} stays null
     *
     * @throws DefinitionLoadException when the expression does not parse
     */
    StateResolver<Object> resolver(NodeMap map) {
        String text = map.requiredString(KEY);
        Expression expression = parse(map, map.requiredNode(KEY), text);
        return entity -> {
            Object state = evaluate(expression, text, entityContext(entity));
            if (state instanceof Enum<?> constant) {
                return constant.name();
            }
            return state == null ? null : state.toString();
        };
    }

    /**
     * Reads a state applier expression, which is an assignment target on the entity.
     *
     * @param map the mapping holding {@code spel}
     *
     * @return an applier assigning the new state id through the expression; SpEL's standard
     *         conversion turns the id into an enum-typed property
     *
     * @throws DefinitionLoadException when the expression does not parse
     */
    StateApplier<Object> applier(NodeMap map) {
        String text = map.requiredString(KEY);
        Expression expression = parse(map, map.requiredNode(KEY), text);
        return (entity, newStateId) -> {
            try {
                expression.setValue(context(entity), newStateId);
            } catch (RuntimeException e) {
                // The type alone: a failure's message may carry the host values it was evaluated against.
                throw new TransfluxValidationException("Failed to assign state applier target '" + text + "': "
                    + e.getClass().getName(), e);
            }
        };
    }

    /**
     * @param entity the entity
     *
     * @return an evaluation context with the entity as root and bound to {@code #entity}
     */
    private StandardEvaluationContext entityContext(Object entity) {
        StandardEvaluationContext context = context(entity);
        context.setVariable("entity", entity);
        return context;
    }

    /**
     * @param root the evaluation's root object
     *
     * @return a fresh evaluation context sharing this load's type locator, accessors and resolvers
     */
    private StandardEvaluationContext context(Object root) {
        StandardEvaluationContext context = new StandardEvaluationContext(root);
        prototype.applyDelegatesTo(context);
        return context;
    }

    private static Expression parse(NodeMap map, Node at, String text) {
        try {
            return PARSER.parseExpression(text);
        } catch (RuntimeException e) {
            // The parser's complaint quotes the expression the author wrote, never host data.
            throw map.error(at, "Invalid SpEL expression '" + text + "': " + e.getMessage(), e);
        }
    }

    private static Object evaluate(Expression expression, String text, StandardEvaluationContext context) {
        try {
            return expression.getValue(context);
        } catch (RuntimeException e) {
            // The type alone: a failure's message may carry the host values it was evaluated against.
            throw new TransfluxValidationException("Failed to evaluate SpEL expression '" + text + "': "
                + e.getClass().getName(), e);
        }
    }

    // SpEL wraps what a getter or a method throws; the host's unchecked failure goes on as it is, so a route matches it.
    private static void rethrowHostFailure(EvaluationException e) {
        Throwable cause = e instanceof ExpressionInvocationTargetException ? e.getCause() : null;
        for (Throwable link = e.getCause(); cause == null && link != null; link = link.getCause()) {
            if (link instanceof InvocationTargetException invocation) {
                cause = invocation.getTargetException();
            }
        }
        if (cause instanceof Error error) {
            throw error;
        }
        if (cause instanceof RuntimeException unchecked && !(cause instanceof EvaluationException)) {
            throw unchecked;
        }
    }

    private static String unboundVariable(SpelNode node, Set<String> variables) {
        if (node instanceof VariableReference) {
            String name = node.toStringAST().substring(1);
            if (!name.equals("this") && !name.equals("root") && !variables.contains(name)) {
                return node.toStringAST();
            }
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            String unbound = unboundVariable(node.getChild(i), variables);
            if (unbound != null) {
                return unbound;
            }
        }
        return null;
    }

    /**
     * Adapts the host's function, refusing a {@code null} and naming the bean when it throws, so a
     * misspelled name fails rather than evaluating to {@code null}.
     */
    private static BeanResolver beans(Function<? super String, ?> beanResolver) {
        return (context, name) -> {
            Object bean;
            try {
                bean = beanResolver.apply(name);
            } catch (RuntimeException e) {
                throw new AccessException("Bean '" + name + "' could not be resolved", e);
            }
            if (bean == null) {
                throw new AccessException("No bean named '" + name + "'");
            }
            return bean;
        };
    }
}
