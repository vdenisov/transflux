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

import static org.transflux.core.Preconditions.requireNotBlank;
import static org.transflux.core.Preconditions.requireNotNull;

/**
 * Package-private reference to an action inside a composite operation's declaration-time member
 * list.
 * <p>
 * A member is either named by id - the callee is registered elsewhere, and which form it was
 * authored in is a property of that registration rather than of this call site - or declared
 * inline, in which case the declaring form is captured as an {@link ActionKind} and travels onto
 * the bound record. Either way there is a single {@linkplain #resolve(StateMachineSnapshot, Registry,
 * String) resolve} that hands back a {@link BoundAction}; the composite executor never has to ask
 * what kind of member it is holding.
 * <p>
 * A by-id reference may carry the call-site mapping that builds the callee's context; without one
 * the enclosing context is handed over as it is. An inline declaration runs against the enclosing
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
     * Returns the def this member declares in place, which the three def-carrying forms answer
     * with their own; a by-id reference and a step declared from an instance have none.
     *
     * @return the declared def, or {@code null}
     */
    default ActionDefImpl<?, ?, ?> def() {
        return null;
    }

    /**
     * Resolves this reference against the enclosing composite's lexical-scope {@link Registry}
     * and returns the matching action component - the bound action, tagged with the context type
     * it was declared against.
     *
     * @param definition the definition being built, searched for where an unresolved id does live
     * @param scopeRegistry the enclosing composite's scope registry; resolution walks the
     *                      parent chain up to the state-machine root
     * @param ownerLabel names the position that declared this reference (a container, or one
     *                   branch of a choice), surfaced in the error message when it does
     *                   not resolve
     * @param excludingScopeId the scope key of the position whose own scope the diagnostic
     *                             enrichment must skip
     *
     * @return the resolved component; never {@code null}
     *
     * @throws TransfluxValidationException if no entry is registered under {@link #id()} in
     *         the scope chain, or the matched entry is not an action
     */
    default Component.Action<T, ?> resolve(StateMachineDefImpl<T> definition, Registry<T> scopeRegistry,
                                           String ownerLabel, String excludingScopeId) {
        Optional<Component<T>> resolved = scopeRegistry.resolve(id());
        if (resolved.isEmpty()) {
            throw new TransfluxValidationException(
                unknownIdMessage(id(), definition, ownerLabel, excludingScopeId));
        }

        Component<T> component = resolved.get();
        if (!(component instanceof Component.Action<T, ?> action)) {
            throw new TransfluxValidationException(
                ownerLabel + " references id '" + id() + "' which is registered as a "
                    + component.getClass().getSimpleName().toLowerCase()
                    + ", not an action");
        }

        return action;
    }

    /**
     * Deposits any inline-declaration payloads this reference carries into the supplied sink.
     * By-id references no-op (they contribute nothing to the enclosing scope); an inline
     * declaration pushes itself into the sink, and the two forms that own a scope - a nested
     * container and a choice - hand the sink their def so it can allocate that scope before
     * registering them. Drives the scope-binding pass on {@link OperationDefImpl}.
     */
    default void collectInlineRegistrations(InlineRegistrationSink<T, C> sink) {
        // by-id references contribute no inline registration; overridden in the inline variants
    }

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
     * Visits every member nested beneath this reference. Only a {@link Choice} nests
     * anything - its branches are member lists like any other - so every other variant no-ops.
     * A by-id reference is deliberately not followed: it names a component resolved elsewhere,
     * and following it would turn a finite source tree into a graph that can cycle.
     *
     * @param visitor receives each nested member, in declaration order
     */
    default void visitNestedMembers(Consumer<ActionRef<T, C>> visitor) {
        // only a choice nests a member list
    }

    /**
     * Builds the "unknown id" diagnostic for a failing resolution, enriching it with the composite
     * that does hold the id inline when there is one.
     * <p>
     * The holder is named without claiming how it relates to the failing position: the scan is
     * transitive, so it reaches a nested composite as readily as a sibling, and the two want
     * different remedies. Naming an enclosing scope covers both.
     */
    static String unknownIdMessage(String id, StateMachineDefImpl<?> definition,
                                   String ownerLabel, String excludingScopeId) {
        String base = ownerLabel + " references unknown action id '" + id + "' in its scope";
        return definition.findInlineScopeHolding(id, excludingScopeId)
            .map(holder -> base + ". An inline action with this id is registered in " + holder
                + ", whose inline registrations are only visible inside its own subtree."
                + " Declare it in a scope that encloses both positions if shared use is intended.")
            .orElse(base);
    }

    static <T, C> ActionRef<T, C> byId(String id) {
        return new ById<>(id, null);
    }

    static <T, C> ActionRef<T, C> byId(String id, ContextMapper<Object, Object, Object> mapper) {
        // Pass-through is byId(id); a null here would be a mapping lost on the way.
        return new ById<>(id, requireNotNull(mapper, "Context mapping"));
    }

    static <T, C> ActionRef<T, C> inline(String id, Step<? super T, ? super C> step, ActionKind kind) {
        return new InlineInstance<>(id, step, kind);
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
    }

    @SuppressWarnings("ClassEscapesDefinedScope")
    record InlineInstance<T, C>(String id, Step<? super T, ? super C> step, ActionKind kind)
        implements ActionRef<T, C> {

        public InlineInstance {
            requireNotBlank(id, "Action reference ID");
            requireNotNull(step, "Step");
            requireNotNull(kind, "Inline action kind");
        }

        @Override
        public void collectInlineRegistrations(InlineRegistrationSink<T, C> sink) {
            sink.registerInlineAction(id, step, kind);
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
        public void collectInlineRegistrations(InlineRegistrationSink<T, C> sink) {
            sink.registerInlineStepDef(id, def);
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
        public void collectInlineRegistrations(InlineRegistrationSink<T, C> sink) {
            sink.registerChoice(id, def);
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
     * A declarative container declared in place. Like a choice, and unlike an inline step, it
     * owns a lexical scope, so its inline registrations land beneath it rather than in the
     * enclosing one - which is why it hands the sink the whole def rather than depositing its
     * children into the enclosing scope first.
     */
    @SuppressWarnings("ClassEscapesDefinedScope")
    record InlineOperation<T, C>(String id, OperationDefImpl<T, C> def)
        implements ActionRef<T, C> {

        public InlineOperation {
            requireNotBlank(id, "Action reference ID");
            requireNotNull(def, "Inline operation def");
        }

        @Override
        public void collectInlineRegistrations(InlineRegistrationSink<T, C> sink) {
            sink.registerInlineOperation(id, def);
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
