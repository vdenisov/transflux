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

package org.transflux.core.condition;

import org.transflux.core.exception.TransfluxValidationException;

import static org.transflux.core.Preconditions.requireNotBlank;

/**
 * An expression's text, written where a condition or an event filter is declared. A static
 * factory names the language the text is written in; {@link #spel(String)} is the one there is.
 * The text is parsed by the def call it is handed to, not here.
 */
public final class Expression {

    private final String text;

    private Expression(String text) {
        this.text = requireNotBlank(text, "Expression");
    }

    /**
     * Returns a SpEL expression. An expression declared in place without an id is named by this
     * text, its whitespace collapsed to single spaces, in log lines and on a failed condition.
     *
     * @param text the SpEL expression text; never {@code null} or blank
     *
     * @return the expression
     *
     * @throws TransfluxValidationException if {@code text} is {@code null} or blank
     */
    public static Expression spel(String text) {
        return new Expression(text);
    }

    /**
     * Returns the expression's text.
     *
     * @return the text; never {@code null} or blank
     */
    public String text() {
        return text;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Expression expression && text.equals(expression.text);
    }

    @Override
    public int hashCode() {
        return text.hashCode();
    }

    @Override
    public String toString() {
        return text;
    }
}
