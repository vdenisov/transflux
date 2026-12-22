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
import org.transflux.core.action.ContextMapper;
import org.transflux.core.action.Step;
import org.transflux.core.exception.TransfluxValidationException;

import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.transflux.core.Preconditions.requireNotBlank;
import static org.transflux.core.Preconditions.requireNotNull;

/**
 * Package-private reference to an action inside a member list, as declared.
 * <p>
 * A member is either named by id - the callee is registered on the state machine, and which form it
 * was authored in is a property of that registration rather than of this call site - or declared in
 * place, in which case it is built where it is bound and nothing else can reach it. Either way
 * {@link #bind} hands back one {@link CompositeMember}; the executor holding it never has to ask
 * what kind of member it is.
 * <p>
 * A by-id reference may carry the call-site mapping that builds the callee's context; without one
 * the enclosing context is handed over as it is. A declaration runs against the enclosing
 * sequence's context and needs no boundary mapping.
 *
 * @param <T> the entity type the surrounding state machine manages
 * @param <C> the host-supplied context type carried through transition execution
 */
sealed interface ActionRef<T, C>
    permits ActionRef.ById, ActionRef.InlineInstance, ActionRef.InlineDef,
            ActionRef.Choice, ActionRef.InlineOperation {

    String id();

    /**
     * Returns the call-site mapping for this member. Only a by-id reference may carry one.
     *
     * @return the mapping, or {@code null} for pass-through
     */
    default ContextMapper<Object, Object, Object> mapper() {
        return null;
    }

    /**
     * Returns the form this member declares in place.
     *
     * @return the declaring form, or {@code null} for a by-id reference
     */
    default ActionKind kind() {
        return null;
    }

    /**
     * Returns the def this member declares in place, which the three def-carrying forms answer
     * with their own; a by-id reference and a step declared from an instance have none.
     *
     * @return the declared def, or {@code null}
     */
    default ActionDefImpl<?, ?, ?> def() {
        return null;
    }

    /**
     * Binds this member for one build: a reference to the registered action it names, a declaration
     * to the action it builds - members included, for a form that holds them.
     *
     * @param registered the state machine's registrations
     * @param build the build in progress, which a declaration builds in
     * @param sequencePosition the position of the sequence holding this member, which a by-id
     *                         reference names when it does not bind; a declaration carries its own
     *
     * @return the bound member
     *
     * @throws TransfluxValidationException if a reference names no registered action
     */
    CompositeMember<T, C> bind(Registry<T> registered, BuildContext<T> build, String sequencePosition);

    /**
     * Visits the def this reference carries, and everything declared beneath it, so the build can
     * run its per-def checks over the whole tree. Only the configurer-declared variants have a def;
     * the rest no-op.
     *
     * @param visitor receives each def this reference brought into existence
     */
    default void visitDefs(Consumer<ActionDefImpl<?, ?, ?>> visitor) {
        // only the configurer-declared variants brought a def into existence
    }

    /**
     * Visits every member nested beneath this reference. Only a {@link Choice} and an
     * {@link InlineOperation} nest anything, so every other variant no-ops. A by-id reference is
     * deliberately not followed: it names a component bound elsewhere, and following it would turn
     * a finite source tree into a graph that can cycle.
     *
     * @param visitor receives each nested member, in declaration order
     */
    default void visitNestedMembers(Consumer<ActionRef<T, C>> visitor) {
        // only a choice and a container nest a member list
    }

    /**
     * Binds a member declared in place: built here, once per build, and run pass-through.
     */
    private static <T, C> CompositeMember<T, C> declared(BoundAction<T, C> bound, Supplier<String> position) {
        if (Loggers.BUILD_BINDING.isDebugEnabled()) {
            Loggers.BUILD_BINDING.debug("Action bound in place, position={}", position.get());
        }
        return new CompositeMember<>(bound, null, null);
    }

    static <T, C> ActionRef<T, C> byId(String id) {
        return new ById<>(id, null);
    }

    static <T, C> ActionRef<T, C> byId(String id, ContextMapper<Object, Object, Object> mapper) {
        // Pass-through is byId(id); a null here would be a mapping lost on the way.
        return new ById<>(id, requireNotNull(mapper, "Context mapping"));
    }

    static <T, C> ActionRef<T, C> inline(String id, Step<? super T, ? super C> step, ActionKind kind,
                                         String position) {
        return new InlineInstance<>(id, step, kind, position);
    }

    static <T, C> ActionRef<T, C> inline(String id, StepDefImpl<T, C> def) {
        return new InlineDef<>(id, def);
    }

    static <T, C> ActionRef<T, C> choice(String id, ChoiceDefImpl<T, C> def) {
        return new Choice<>(id, def);
    }

    static <T, C> ActionRef<T, C> operation(String id, OperationDefImpl<T, C> def) {
        return new InlineOperation<>(id, def);
    }

    /**
     * A reference to an action registered elsewhere.
     *
     * @param id the referenced action's id
     * @param mapper the call-site mapping, or {@code null} for pass-through
     */
    record ById<T, C>(String id, ContextMapper<Object, Object, Object> mapper) implements ActionRef<T, C> {
        public ById {
            requireNotBlank(id, "Action reference ID");
        }

        @Override
        public CompositeMember<T, C> bind(Registry<T> registered, BuildContext<T> build, String sequencePosition) {
            Optional<Component<T>> found = registered.get(id);
            if (found.isEmpty()) {
                throw new TransfluxValidationException(sequencePosition + " references unknown action id '" + id
                    + "': a reference reaches registered actions only, and an action declared in place"
                    + " is referenced by nothing");
            }
            if (!(found.get() instanceof Component.Action<T, ?> action)) {
                throw new TransfluxValidationException(sequencePosition + " references id '" + id
                    + "' which is registered as a condition, not an action");
            }
            return CompositeMember.of(action, mapper);
        }
    }

    /**
     * A step declared in place from an instance, the one form with no def to carry its position.
     *
     * @param id the step's id
     * @param step the step
     * @param kind the declaring form
     * @param position where the step is declared, composed by the sequence declaring it
     */
    @SuppressWarnings("ClassEscapesDefinedScope")
    record InlineInstance<T, C>(String id, Step<? super T, ? super C> step, ActionKind kind, String position)
        implements ActionRef<T, C> {

        public InlineInstance {
            requireNotBlank(id, "Action reference ID");
            requireNotNull(step, "Step");
            requireNotNull(kind, "Inline action kind");
            requireNotNull(position, "Position");
        }

        @Override
        public CompositeMember<T, C> bind(Registry<T> registered, BuildContext<T> build, String sequencePosition) {
            return declared(BoundAction.of(id, step, kind), () -> position);
        }
    }

    /**
     * An inline declaration made through a configurer, which - unlike the bare instance form -
     * has a def behind it and can therefore carry listeners and a compensation.
     */
    @SuppressWarnings("ClassEscapesDefinedScope")
    record InlineDef<T, C>(String id, StepDefImpl<T, C> def)
        implements ActionRef<T, C> {

        public InlineDef {
            requireNotBlank(id, "Action reference ID");
            requireNotNull(def, "Inline step def");
        }

        @Override
        public ActionKind kind() {
            return ActionKind.STEP;
        }

        @Override
        public CompositeMember<T, C> bind(Registry<T> registered, BuildContext<T> build, String sequencePosition) {
            return declared(def.buildBoundAction(build), def::positionLabel);
        }

        @Override
        public void visitDefs(Consumer<ActionDefImpl<?, ?, ?>> visitor) {
            def.visitDefs(visitor);
        }
    }

    @SuppressWarnings("ClassEscapesDefinedScope")
    record Choice<T, C>(String id, ChoiceDefImpl<T, C> def)
        implements ActionRef<T, C> {

        public Choice {
            requireNotBlank(id, "Action reference ID");
            requireNotNull(def, "Choice def");
        }

        @Override
        public ActionKind kind() {
            return ActionKind.CHOICE;
        }

        @Override
        public CompositeMember<T, C> bind(Registry<T> registered, BuildContext<T> build, String sequencePosition) {
            CompositeMember<T, C> member = declared(def.buildBound(build), def::positionLabel);
            // After the choice is built, so a failure names the outer position first.
            def.bindMembers(registered, build);
            return member;
        }

        @Override
        public void visitDefs(Consumer<ActionDefImpl<?, ?, ?>> visitor) {
            def.visitDefs(visitor);
        }

        @Override
        public void visitNestedMembers(Consumer<ActionRef<T, C>> visitor) {
            def.visitBranchMembers(visitor);
        }
    }

    /**
     * A declarative container declared in place.
     */
    @SuppressWarnings("ClassEscapesDefinedScope")
    record InlineOperation<T, C>(String id, OperationDefImpl<T, C> def)
        implements ActionRef<T, C> {

        public InlineOperation {
            requireNotBlank(id, "Action reference ID");
            requireNotNull(def, "Inline operation def");
        }

        @Override
        public ActionKind kind() {
            return ActionKind.OPERATION;
        }

        @Override
        public CompositeMember<T, C> bind(Registry<T> registered, BuildContext<T> build, String sequencePosition) {
            CompositeMember<T, C> member = declared(def.buildBound(build), def::positionLabel);
            def.bindMembers(registered, build);
            return member;
        }

        @Override
        public void visitDefs(Consumer<ActionDefImpl<?, ?, ?>> visitor) {
            def.visitDefs(visitor);
        }

        @Override
        public void visitNestedMembers(Consumer<ActionRef<T, C>> visitor) {
            def.visitMembers(visitor);
        }
    }
}
