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

package org.transflux.core.action;

/**
 * The form an action was authored in: a {@link Step}, an operation or a choice.
 * <p>
 * Every form runs through the same path; this records which one produced an action, so
 * diagnostics can name the thing the way its author wrote it rather than flattening everything
 * to "action". The kind is metadata: it does not select an execution path,
 * and two actions of different kinds at the same position behave identically.
 */
public enum ActionKind {

    /**
     * An imperative action - a Java body, declared through a {@code step(...)} form. It is a leaf:
     * it has no members and runs no other action.
     */
    STEP,

    /**
     * A declarative action - an ordered member list, declared through an {@code operation(...)}
     * form. Declaration order is execution order.
     */
    OPERATION,

    /**
     * A declarative action - branches whose conditions are evaluated in declaration order, the
     * first that holds running its members - declared through a {@code choice(...)} form.
     */
    CHOICE
}
