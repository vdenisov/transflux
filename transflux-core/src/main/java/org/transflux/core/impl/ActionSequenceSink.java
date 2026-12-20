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
import org.transflux.core.action.ChoiceDef;
import org.transflux.core.action.ContextMapper;
import org.transflux.core.action.ForkableContext;
import org.transflux.core.action.OperationDef;
import org.transflux.core.action.Step;
import org.transflux.core.action.StepDef;
import org.transflux.core.exception.TransfluxValidationException;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;

import static org.transflux.core.Preconditions.requireNotBlank;
import static org.transflux.core.Preconditions.requireNotNull;

/**
 * Storage and validation for the member grammar every ordered action list exposes - a declarative
 * container, a choice's branch, its default branch, a transition's body and its async actions. Each
 * position holds one sink, and {@link ActionSequenceDelegate} writes its public verbs over it once,
 * so validation order, argument labels and the configurer guard live here alone. The owner is typed
 * as {@link ConfigurableDefImpl}, the closest ancestor the positions share, which supplies the
 * configurer guard, the def label and {@link ConfigurableDefImpl#runConfigurer}.
 *
 * @param <T> the entity type the surrounding state machine manages
 * @param <C> the context type the enclosing sequence runs against
 */
final class ActionSequenceSink<T, C> {

    private final ConfigurableDefImpl owner;

    private final List<ActionRef<T, C>> members = new ArrayList<>();

    private final boolean asyncActions;

    /**
     * Creates a sink for one member list whose members are waited for.
     *
     * @param owner the def whose configurer guard gates every declaration
     */
    ActionSequenceSink(ConfigurableDefImpl owner) {
        this(owner, false);
    }

    /**
     * Creates a sink for one member list.
     *
     * @param owner the def whose configurer guard gates every declaration
     * @param asyncActions whether the list is a transition's async actions, whose members never
     *                     write back
     */
    ActionSequenceSink(ConfigurableDefImpl owner, boolean asyncActions) {
        this.owner = owner;
        this.asyncActions = asyncActions;
    }

    void run(String id) {
        owner.requireConfigurerActive("run");
        members.add(ActionRef.byId(id));
    }

    void run(String id, ContextMapper<? super T, ? super C, ?> mapping) {
        owner.requireConfigurerActive("run");
        requireNotBlank(id, "Action reference ID");
        requireNotNull(mapping, "Context mapping");
        members.add(ActionRef.byId(id, untyped(mapping)));
    }

    <N> void run(String id, BiFunction<? super T, ? super C, ? extends N> to,
                 BiConsumer<? super C, ? super N> from) {
        owner.requireConfigurerActive("run");
        requireNotBlank(id, "Action reference ID");
        requireNotNull(to, "Mapping function");
        requireNotNull(from, "Write-back function");
        if (asyncActions) {
            throw new TransfluxValidationException(
                "Action '" + id + "' in " + owner.defLabel() + " is given a write-back function,"
                    + " which could never run: nothing waits for an async action to take its result");
        }
        members.add(ActionRef.byId(id, untyped(new WriteBack<T, C, N>(to, from))));
    }

    void step(String id, Step<? super T, ? super C> step) {
        owner.requireConfigurerActive("step");
        requireNotBlank(id, "Step ID");
        requireNotNull(step, "Step");
        members.add(ActionRef.inline(id, step, ActionKind.STEP));
    }

    void step(String id, Consumer<StepDef<T, C>> configurer) {
        owner.requireConfigurerActive("step");
        requireNotBlank(id, "Step ID");
        requireNotNull(configurer, "Step configurer");
        StepDefImpl<T, C> def = new StepDefImpl<>(id);
        ConfigurableDefImpl.runConfigurer(def, configurer);
        members.add(ActionRef.inline(id, def));
    }

    void choice(String id, Consumer<ChoiceDef<T, C>> configurer) {
        owner.requireConfigurerActive("choice");
        requireNotBlank(id, "Choice ID");
        requireNotNull(configurer, "Choice configurer");

        ChoiceDefImpl<T, C> def = new ChoiceDefImpl<>(id);
        ConfigurableDefImpl.runConfigurer(def, configurer);
        members.add(ActionRef.choice(id, def));
    }

    void operation(String id, Consumer<OperationDef<T, C>> configurer) {
        owner.requireConfigurerActive("operation");
        requireNotBlank(id, "Operation ID");
        requireNotNull(configurer, "Operation configurer");

        OperationDefImpl<T, C> def = new OperationDefImpl<>(id);
        ConfigurableDefImpl.runConfigurer(def, configurer);
        members.add(ActionRef.operation(id, def));
    }

    /**
     * Returns the declared members in declaration order.
     *
     * @return an unmodifiable view of the member list
     */
    List<ActionRef<T, C>> members() {
        return Collections.unmodifiableList(members);
    }

    /**
     * Visits every member of this sequence and, recursively, every member nested inside one -
     * a choice member's branches and their own nested choices.
     * <p>
     * The walk terminates by construction: the edge set is the source nesting, every
     * {@code choice(...)} and {@code branch(...)} constructs a fresh def, no DSL method
     * accepts an already-built one, and the configurer guard makes a def inert once its lambda
     * returns - so the structure is a finite tree rather than a graph. Only a by-id reference
     * can close a loop, and this walk does not follow one.
     *
     * @param visitor receives each member, in declaration order, outermost first
     */
    void visitAllMembers(Consumer<ActionRef<T, C>> visitor) {
        for (ActionRef<T, C> member : members) {
            visitor.accept(member);
            member.visitNestedMembers(visitor);
        }
    }

    /**
     * Walks this sequence's action refs and forwards each to the supplied sink. By-id refs
     * no-op; inline refs push themselves; choice refs recurse into their branches and then
     * register their own bound action.
     *
     * @param sink receives each inline declaration
     */
    void collectInlineRegistrations(InlineRegistrationSink<T, C> sink) {
        for (ActionRef<T, C> member : members) {
            member.collectInlineRegistrations(sink);
        }
    }

    /**
     * Visits the def carried by every member of this sequence, and everything declared beneath it.
     *
     * @param visitor receives each def declared in this sequence
     */
    void visitDefs(Consumer<ActionDefImpl<?, ?, ?>> visitor) {
        for (ActionRef<T, C> member : members) {
            member.visitDefs(visitor);
        }
    }

    /**
     * Records the context each inline declaration in this sequence runs against - the enclosing
     * sequence's, which is what a by-id reference to it is checked against - descending into the
     * two forms that hold members of their own.
     *
     * @param scopeContext the context type this sequence's members run against; {@code null} is
     *                     read as {@code Object}
     * @param declaringScope the key of the scope these declarations register into - the enclosing
     *                       container's, or the choice's when this is one of its branches
     * @param sink receives each inline declaration, with the scope that holds it
     */
    void collectMemberContexts(Class<?> scopeContext, String declaringScope,
                               InlineContextSink sink) {
        Class<?> effectiveScope = scopeContext != null ? scopeContext : Object.class;

        for (ActionRef<T, C> ref : members) {
            if (ref instanceof ActionRef.ById) {
                continue;
            }

            sink.accept(ref.id(), effectiveScope, declaringScope, ref.def());

            if (ref instanceof ActionRef.Choice<T, C> choice) {
                choice.def().collectMemberContexts(effectiveScope, sink);
            } else if (ref instanceof ActionRef.InlineOperation<T, C> nested) {
                nested.def().collectMemberContexts(effectiveScope, sink);
            }
        }
    }

    /**
     * Build-time check over every member: that a by-id reference's context crossing is legal, and
     * that a nested declaration's members are checked too.
     *
     * @param scopeContext the enclosing context type; {@code null} is read as {@code Object}
     * @param scopeLabel names this sequence in a rejection message
     * @param visibleScopes the keys of the scopes a reference from here resolves through, innermost
     *                      first
     * @param smDef the state-machine def whose component registrations the check consults
     */
    void checkRefs(Class<?> scopeContext, String scopeLabel, List<String> visibleScopes,
                   StateMachineDefImpl<T> smDef) {
        Class<?> effectiveScope = scopeContext != null ? scopeContext : Object.class;

        for (ActionRef<T, C> ref : members) {
            if (ref instanceof ActionRef.ById<T, ?> byId) {
                Class<?> componentCtx = smDef.componentContextTypeOrDefault(byId.id(),
                                                                            visibleScopes);
                // A mapping's types are erased; what it produces is checked against the callee at each dispatch.
                if (byId.mapper() == null && componentCtx != Object.class
                        && !componentCtx.isAssignableFrom(effectiveScope)) {
                    throw new TransfluxValidationException(
                        "Context type mismatch: " + scopeLabel + " (context " + effectiveScope.getName()
                            + ") references action '" + byId.id() + "' declared for context "
                            + componentCtx.getName() + " without a mapper; supply a mapper to bridge the boundary");
                }
            } else if (ref instanceof ActionRef.Choice<T, C> choice) {
                choice.def().checkRefs(effectiveScope, scopeLabel + " > " + choice.def().defLabel(),
                                       visibleScopes, smDef);
            } else if (ref instanceof ActionRef.InlineOperation<T, C> nested) {
                nested.def().checkRefs(effectiveScope, scopeLabel + " > " + nested.def().defLabel(),
                                       visibleScopes, smDef);
            }
        }
    }

    /**
     * Warns for each member of a transition's async actions which would share the transition's
     * context with the host, which goes on using it once the transition returns. Nothing is
     * rejected: a shared context may be exactly what the author intended.
     *
     * @param scopeContext the transition's context type
     * @param transitionId the transition's id
     */
    void warnSharedAsyncContexts(Class<?> scopeContext, String transitionId) {
        for (ActionRef<T, C> ref : members) {
            // A mapper produces the member's own context, so there is nothing left to share.
            if (ref.mapper() != null
                    || scopeContext == Void.class
                    || ForkableContext.class.isAssignableFrom(scopeContext)) {
                continue;
            }

            if (scopeContext == Object.class) {
                Loggers.BUILD_VALIDATION.warn(
                    "Async action may share the transition's context; the transition declares no"
                        + " context type, so forkability cannot be checked - declare one, implement"
                        + " ForkableContext, or register the action and map at a run call site,"
                        + " transitionId={}, actionId={}",
                    transitionId, ref.id());
            } else {
                Loggers.BUILD_VALIDATION.warn(
                    "Async action shares the transition's context; implement ForkableContext, or"
                        + " register the action and map at a run call site, transitionId={}, actionId={},"
                        + " contextType={}",
                    transitionId, ref.id(), scopeContext.getName());
            }
        }
    }

    // Erased at the sink: the runtime hands a mapping Objects, and checks what it produces at dispatch.
    @SuppressWarnings("unchecked")
    private static ContextMapper<Object, Object, Object> untyped(ContextMapper<?, ?, ?> mapping) {
        return (ContextMapper<Object, Object, Object>) mapping;
    }

    /**
     * The two functions of {@code run(id, to, from)} as one mapping.
     *
     * @param to builds the callee's context
     * @param from writes the callee's results back
     */
    private record WriteBack<T, C, N>(BiFunction<? super T, ? super C, ? extends N> to,
                                      BiConsumer<? super C, ? super N> from)
        implements ContextMapper<T, C, N> {

        @Override
        public N mapTo(T entity, C context) {
            return to.apply(entity, context);
        }

        @Override
        public void mapFrom(C context, N result) {
            from.accept(context, result);
        }
    }
}
