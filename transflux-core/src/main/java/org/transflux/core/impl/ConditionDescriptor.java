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

import org.transflux.core.condition.Condition;

import java.util.function.BiPredicate;

import static org.transflux.core.Preconditions.requireNotBlank;
import static org.transflux.core.Preconditions.requireNotNull;

/**
 * The four forms a condition is declared in at a condition position: a reference to a registered
 * condition, a {@link Condition} instance, a {@link BiPredicate} over {@code (entity, context)},
 * or a SpEL expression. Only the expression form may omit its id, and is then named by its text.
 */
sealed interface ConditionDescriptor
    permits ConditionDescriptor.Reference,
            ConditionDescriptor.InstanceBased,
            ConditionDescriptor.PredicateBased,
            ConditionDescriptor.ExpressionBased {

    /**
     * Returns the explicit id, or {@code null} for an expression named by its text.
     *
     * @return the explicit id, or {@code null}
     */
    String id();

    record Reference(String id) implements ConditionDescriptor {
        public Reference {
            requireNotBlank(id, "Condition reference ID");
        }
    }

    record InstanceBased(String id, Condition<?, ?> condition) implements ConditionDescriptor {
        public InstanceBased {
            requireNotBlank(id, "Condition ID");
            requireNotNull(condition, "Condition");
        }
    }

    record PredicateBased(String id, BiPredicate<?, ?> predicate) implements ConditionDescriptor {
        public PredicateBased {
            requireNotBlank(id, "Condition ID");
            requireNotNull(predicate, "Predicate");
        }
    }

    record ExpressionBased(String id, String expression) implements ConditionDescriptor {
        public ExpressionBased {
            if (id != null) {
                requireNotBlank(id, "Condition ID");
            }
            requireNotBlank(expression, "Expression");
        }

        /**
         * Returns what names this condition: its id, else its text on one line, so a multi-line
         * expression still logs as one line.
         *
         * @return the name; never {@code null}
         */
        String name() {
            return id != null ? id : expression.strip().replaceAll("\\s+", " ");
        }
    }
}
