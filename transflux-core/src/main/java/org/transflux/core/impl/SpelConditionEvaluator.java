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


import org.springframework.expression.AccessException;
import org.springframework.expression.BeanResolver;
import org.springframework.expression.Expression;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.StandardEvaluationContext;
import org.springframework.expression.spel.support.StandardTypeLocator;
import org.transflux.core.exception.TransfluxValidationException;
import org.transflux.core.condition.Condition;
import org.transflux.core.transition.Transition;

import java.util.function.Function;

import static org.transflux.core.Preconditions.requireNotBlank;

/**
 * Parses and evaluates the SpEL a definition writes. One instance serves one build: it resolves
 * {@code T(...)} type references through the definition's class loader, whichever thread evaluates,
 * and shares one set of accessors and resolvers across every evaluation. Whoever binds an
 * expression holds its parsed form, so it lives exactly as long as the definition that declared it.
 * <p>
 * Evaluation binds the entity as the SpEL root object and exposes the context and the
 * per-execution {@link Transition} view as the SpEL variables {@code #context} and
 * {@code #transition} respectively. The entity is bound a second time as {@code #entity}, which
 * is how an expression passes it to a method whole - the root has no other spelling.
 */
final class SpelConditionEvaluator {

    private static final ExpressionParser PARSER = new SpelExpressionParser();

    private final StandardEvaluationContext prototype = new StandardEvaluationContext();

    /**
     * @param classLoader the class loader type references in the definition's expressions resolve through
     * @param beanResolver what {@code @name} resolves through, or {@code null} for none
     */
    SpelConditionEvaluator(ClassLoader classLoader, Function<? super String, ?> beanResolver) {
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
     * Parses a condition expression into a condition which evaluates it through this evaluator.
     *
     * @param expression the SpEL expression text
     * @param <T> the entity type
     * @param <C> the context type
     *
     * @return the condition
     *
     * @throws TransfluxValidationException if the expression is blank or cannot be parsed
     */
    <T, C> Condition<T, C> condition(String expression) {
        Expression parsed = parse(expression);
        return (entity, context, transition) -> evaluate(parsed, entity, context, transition);
    }

    /**
     * Parses an event-filter expression into a filter which evaluates it through this evaluator.
     *
     * @param expression the SpEL expression text
     * @param <T> the entity type
     *
     * @return the filter
     *
     * @throws TransfluxValidationException if the expression is blank or cannot be parsed
     */
    <T> EventFilter<T> eventFilter(String expression) {
        Expression parsed = parse(expression);
        return (eventData, entity, context) -> evaluateEventFilter(parsed, entity, eventData, context);
    }

    /**
     * Evaluates a parsed condition expression against the supplied scope.
     *
     * @param expression the parsed expression
     * @param entity the entity bound as the SpEL root object and as {@code #entity}; may be {@code null}
     * @param context the host-supplied context bound as {@code #context}; may be {@code null}
     * @param transition the read-only transition view bound as {@code #transition}; may be {@code null}
     * @param <T> the entity type
     * @param <C> the context type
     *
     * @return the boolean result of evaluating the expression
     *
     * @throws TransfluxValidationException if evaluation fails or does not yield a {@code Boolean}
     */
    <T, C> boolean evaluate(Expression expression, T entity, C context, Transition transition) {
        StandardEvaluationContext evalContext = context(entity);
        evalContext.setVariable("entity", entity);
        evalContext.setVariable("context", context);
        evalContext.setVariable("transition", transition);

        return evaluateBoolean(expression, evalContext);
    }

    /**
     * Evaluates a parsed event-filter expression, which binds the entity as the root and as
     * {@code #entity}, the event payload as {@code #event}, and the context as {@code #context}.
     *
     * @param expression the parsed expression
     * @param entity the entity bound as the SpEL root object and as {@code #entity}; may be {@code null}
     * @param eventData the event payload bound as {@code #event}; may be {@code null}
     * @param context the host-supplied context bound as {@code #context}; may be {@code null}
     * @param <T> the entity type
     *
     * @return the boolean result of evaluating the expression
     *
     * @throws TransfluxValidationException if evaluation fails or does not yield a {@code Boolean}
     */
    <T> boolean evaluateEventFilter(Expression expression, T entity, Object eventData, Object context) {
        StandardEvaluationContext evalContext = context(entity);
        evalContext.setVariable("entity", entity);
        evalContext.setVariable("event", eventData);
        evalContext.setVariable("context", context);

        return evaluateBoolean(expression, evalContext);
    }

    /**
     * Parses an expression and discards it, so a malformed one is refused where it is declared
     * rather than at its first evaluation.
     *
     * @param expression the SpEL expression text
     *
     * @throws TransfluxValidationException if the expression is blank or cannot be parsed
     */
    static void validate(String expression) {
        parse(expression);
    }

    /**
     * Parses one expression, keeping the parser's own complaint in the message.
     * <p>
     * This is the one place the framework repeats a failure's message rather than its type, and it
     * is safe for the reason the redaction exists: parsing reads the expression the definition
     * author wrote - already quoted here - and no entity or context, so the parser has no host data
     * to leak. It is also the only diagnostic there is, since "the expression is invalid" without
     * saying where is not something an author can act on.
     *
     * @param expression the SpEL expression text
     *
     * @return the parsed expression
     *
     * @throws TransfluxValidationException if the expression is blank or cannot be parsed
     */
    static Expression parse(String expression) {
        requireNotBlank(expression, "Expression");
        try {
            return PARSER.parseExpression(expression);
        } catch (RuntimeException e) {
            throw new TransfluxValidationException(
                "Invalid SpEL expression '" + expression + "': " + e.getMessage(), e);
        }
    }

    private StandardEvaluationContext context(Object root) {
        StandardEvaluationContext evalContext = new StandardEvaluationContext(root);
        prototype.applyDelegatesTo(evalContext);
        return evalContext;
    }

    private static boolean evaluateBoolean(Expression expression, StandardEvaluationContext evalContext) {
        Object result;
        try {
            result = expression.getValue(evalContext);
        } catch (RuntimeException e) {
            // Built here rather than up front: this runs per condition, and success is the common case.
            throw new TransfluxValidationException("Failed to evaluate SpEL expression '"
                + expression.getExpressionString() + "': " + e.getClass().getName(), e);
        }

        if (result instanceof Boolean b) {
            return b;
        }

        String resultType = result == null ? "null" : result.getClass().getName();
        throw new TransfluxValidationException("SpEL expression '" + expression.getExpressionString()
            + "' must evaluate to boolean but returned " + resultType);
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
