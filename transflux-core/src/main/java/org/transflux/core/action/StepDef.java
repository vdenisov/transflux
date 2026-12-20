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

import org.transflux.core.exception.TransfluxValidationException;

/**
 * Def-side anchor for an <em>imperative</em> action - one authored as a Java body, supplied as an
 * {@link Step} instance.
 * <p>
 * A {@link Step} carries no identity; identity and context type live here. At build time the
 * framework pairs the step with this def's id so the runtime can report which action ran.
 *
 * <p>This is the counterpart to {@link OperationDef}, which declares the other authoring form:
 * an ordered list of members rather than a body. A step and an operation are the same thing at
 * runtime and are dispatched identically; the distinction is what the author wrote, and it
 * survives only as metadata in diagnostics.
 *
 * <p>The {@code id} is mandatory. {@link #using(Step)} must be called before the enclosing state
 * machine is built; calling it a second time overrides the prior choice.
 *
 * @param <T> the entity type the surrounding state machine manages
 * @param <C> the host-supplied context type this action requires
 */
public interface StepDef<T, C> extends ActionDef<T, C, StepDef<T, C>> {

    /**
     * Wires this def to a pre-constructed {@link Step} instance.
     *
     * @param step the step to invoke; never {@code null}
     *
     * @return this def for chaining
     *
     * @throws TransfluxValidationException if {@code step} is {@code null}
     */
    StepDef<T, C> using(Step<? super T, ? super C> step);

}
