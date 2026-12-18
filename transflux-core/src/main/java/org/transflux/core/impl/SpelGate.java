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

import org.transflux.core.exception.TransfluxValidationException;

import java.util.function.Function;

import static org.transflux.core.Preconditions.requireNotBlank;

/**
 * The way into SpEL from code which runs with {@code spring-expression} absent. Loading
 * {@link SpelConditionEvaluator} loads Spring's types, so this class decides before anything
 * reaches it.
 */
final class SpelGate {

    private static final boolean PRESENT = isSpelPresent();

    private SpelGate() {
    }

    /**
     * Refuses a malformed expression, or any expression when {@code spring-expression} is absent,
     * where it is declared.
     *
     * @param expression the SpEL expression text
     *
     * @throws TransfluxValidationException if the expression is blank or cannot be parsed, or
     *         {@code spring-expression} is not on the classpath
     */
    static void validate(String expression) {
        requireNotBlank(expression, "Expression");
        if (!PRESENT) {
            throw new TransfluxValidationException(
                "Expression '" + expression + "' needs org.springframework:spring-expression on the classpath");
        }
        SpelConditionEvaluator.validate(expression);
    }

    /**
     * Creates the evaluator one build shares. Without {@code spring-expression} there is none:
     * {@link #validate} has refused every expression at its declaring call, so nothing can ask.
     *
     * @param classLoader the class loader type references in the definition's expressions resolve through
     * @param beanResolver what {@code @name} resolves through, or {@code null} for none
     *
     * @return the evaluator, or {@code null} when {@code spring-expression} is not on the classpath
     */
    static SpelConditionEvaluator evaluatorForBuild(ClassLoader classLoader,
                                                    Function<? super String, ?> beanResolver) {
        if (!PRESENT) {
            Loggers.BUILD_BINDING.debug("spring-expression is not on the classpath, building without an expression evaluator");
            return null;
        }
        return new SpelConditionEvaluator(classLoader, beanResolver);
    }

    private static boolean isSpelPresent() {
        try {
            Class.forName("org.springframework.expression.spel.standard.SpelExpressionParser", false,
                SpelGate.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }
}
