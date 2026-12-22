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

import org.transflux.core.action.ActionKind;
import org.transflux.core.exception.TransfluxValidationException;
import org.transflux.core.action.Step;
import org.transflux.core.action.StepDef;

import java.util.List;
import java.util.function.BiConsumer;

import static org.transflux.core.Preconditions.requireNotNull;

/**
 * Default {@link StepDef} implementation - the imperative authoring form.
 * <p>
 * Holds the {@link Step} instance plus the declared context type, last-write-wins. The build
 * resolves the held source into a {@link BoundAction} paired with this def's id.
 *
 * <p>An imperative action declares no members, so the hooks on {@link ActionDefImpl} that walk
 * them are no-ops here.
 *
 * @param <T> the entity type the surrounding state machine manages
 * @param <C> the host-supplied context type this action requires
 */
final class StepDefImpl<T, C> extends ActionDefImpl<T, C, StepDef<T, C>> implements StepDef<T, C> {
    private final InstanceSource<Step<? super T, ? super C>> source;

    /**
     * Registers a step that names no context of its own, so it runs against {@code Object}. A step
     * declared in place is created through {@link #inPlace} instead.
     *
     * @param id the action id
     */
    StepDefImpl(String id) {
        this(id, null, null);
    }

    StepDefImpl(String id, Class<C> contextType) {
        this(id, requireNotNull(contextType, "Step context type"), null);
    }

    private StepDefImpl(String id, Class<C> contextType, ConfigurableDefImpl parent) {
        super(id, "step", "Step ID", contextType, parent);
        this.source = new InstanceSource<>(Loggers.BUILD_VALIDATION, "Step source", positionLabel());
    }

    /**
     * Declares a step in place, which takes the enclosing context and is named by its position.
     *
     * @param id the step id
     * @param parent the def whose sequence declares it
     * @param <T> the entity type
     * @param <C> the enclosing context type
     *
     * @return the def
     */
    static <T, C> StepDefImpl<T, C> inPlace(String id, ConfigurableDefImpl parent) {
        return new StepDefImpl<>(id, null, parent);
    }

    @Override
    public StepDef<T, C> using(Step<? super T, ? super C> step) {
        requireConfigurerActive("using");
        requireNotNull(step, "Step");
        source.setInstance(step);
        return this;
    }

    /**
     * Resolves this def into a {@link BoundAction} pairing the executable with this def's id.
     *
     * @param build the build in progress
     *
     * @return the bound action
     *
     * @throws TransfluxValidationException if no source has been set
     */
    BoundAction<T, C> buildBoundAction(BuildContext<T> build) {
        return BoundAction.of(getId(), source.resolve("Step"), ActionKind.STEP, buildBoundListeners(build),
                              buildCompensationRouter(), buildLoop(build));
    }

    @Override
    BoundAction<T, C> buildBound(BuildContext<T> build) {
        return buildBoundAction(build);
    }

    @Override
    void checkRefs(Class<?> scopeContext, DefinitionValidator<T> validator) {
        // An imperative action declares no members, so there is nothing to check.
    }

    @Override
    void bindMembers(Registry<T> registered, BuildContext<T> build) {
        // An imperative action declares no members.
    }

    @Override
    void collectMemberContexts(Class<?> scopeContext, BiConsumer<ActionDefImpl<?, ?, ?>, Class<?>> sink) {
        // An imperative action declares no members.
    }

    @Override
    List<String> ownByIdReferenceIds() {
        return List.of();
    }

}
