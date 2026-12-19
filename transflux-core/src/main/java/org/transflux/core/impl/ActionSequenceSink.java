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
import org.transflux.core.action.AsyncRejectionPolicy;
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
import java.util.function.Consumer;

import static org.transflux.core.Preconditions.requireNotBlank;
import static org.transflux.core.Preconditions.requireNotNull;

/**
 * Storage and validation for the member grammar every ordered action list exposes - a declarative
 * container, a choice's branch, its default branch, and a transition's body. Each position holds
 * one sink, and {@link ActionSequenceDelegate} writes its public verbs over it once, so validation
 * order, argument labels and the configurer guard live here alone. The owner is typed as
 * {@link ConfigurableDefImpl}, the closest ancestor the positions share, which supplies the
 * configurer guard, the def label and {@link ConfigurableDefImpl#runConfigurer}.
 *
 * @param <T> the entity type the surrounding state machine manages
 * @param <C> the context type the enclosing sequence runs against
 */
final class ActionSequenceSink<T, C> {

    private final ConfigurableDefImpl owner;

    private final List<DeclaredMember<T, C>> members = new ArrayList<>();

    /**
     * Creates a sink for one member list.
     *
     * @param owner the def whose configurer guard gates every declaration
     */
    ActionSequenceSink(ConfigurableDefImpl owner) {
        this.owner = owner;
    }

    void run(String id) {
        reference("run", id, false, null);
    }

    void run(String id, String mapperId) {
        reference("run", id, mapperId, false, null);
    }

    void run(String id, ContextMapper<C, ?> inlineMapper) {
        reference("run", id, inlineMapper, false, null);
    }

    void fork(String id) {
        reference("fork", id, true, null);
    }

    void fork(String id, String mapperId) {
        reference("fork", id, mapperId, true, null);
    }

    void fork(String id, ContextMapper<C, ?> inlineMapper) {
        reference("fork", id, inlineMapper, true, null);
    }

    void fork(String id, AsyncRejectionPolicy policy) {
        requireNotNull(policy, "Async rejection policy");
        reference("fork", id, true, policy);
    }

    void fork(String id, String mapperId, AsyncRejectionPolicy policy) {
        requireNotNull(policy, "Async rejection policy");
        reference("fork", id, mapperId, true, policy);
    }

    void fork(String id, ContextMapper<C, ?> inlineMapper, AsyncRejectionPolicy policy) {
        requireNotNull(policy, "Async rejection policy");
        reference("fork", id, inlineMapper, true, policy);
    }

    void step(String id, Step<? super T, C> step, boolean forked) {
        owner.requireConfigurerActive(verb("step", forked));
        requireNotBlank(id, "Step ID");
        requireNotNull(step, "Step");
        members.add(new DeclaredMember<>(ActionRef.inline(id, step, ActionKind.STEP), forked));
    }

    void step(String id, Consumer<StepDef<T, C>> configurer, boolean forked) {
        owner.requireConfigurerActive(verb("step", forked));
        requireNotBlank(id, "Step ID");
        requireNotNull(configurer, "Step configurer");
        StepDefImpl<T, C> def = new StepDefImpl<>(id);
        ConfigurableDefImpl.runConfigurer(def, configurer);
        members.add(new DeclaredMember<>(ActionRef.inline(id, def), forked));
    }

    <N> void step(String id, Class<N> contextType, MapperRef mapperRef, Step<? super T, N> step,
               boolean forked) {
        typedStep(id, contextType, mapperRef, def -> def.using(step), forked);
    }

    <N> void step(String id, Class<N> contextType, MapperRef mapperRef,
               Consumer<StepDef<T, N>> configurer, boolean forked) {
        requireNotNull(configurer, "Step configurer");
        typedStep(id, contextType, mapperRef, configurer, forked);
    }

    void choice(String id, Consumer<ChoiceDef<T, C>> configurer,
             boolean forked) {
        owner.requireConfigurerActive(verb("choice", forked));
        requireNotBlank(id, "Choice ID");
        requireNotNull(configurer, "Choice configurer");

        ChoiceDefImpl<T, C> def = new ChoiceDefImpl<>(id);
        ConfigurableDefImpl.runConfigurer(def, configurer);
        members.add(new DeclaredMember<>(ActionRef.choice(id, def), forked));

    }

    <N> void choice(String id, Class<N> contextType, MapperRef mapperRef,
                 Consumer<ChoiceDef<T, N>> configurer, boolean forked) {
        owner.requireConfigurerActive(verb("choice", forked));
        requireNotBlank(id, "Choice ID");
        requireNotNull(contextType, "Choice context type");
        requireNotNull(configurer, "Choice configurer");

        ChoiceDefImpl<T, N> def = new ChoiceDefImpl<>(id, contextType);
        ConfigurableDefImpl.runConfigurer(def, configurer);
        members.add(new DeclaredMember<>(ActionRef.choice(id, erase(def), mapperRef),
                                         forked));

    }

    void operation(String id, Consumer<OperationDef<T, C>> configurer, boolean forked) {
        owner.requireConfigurerActive(verb("operation", forked));
        requireNotBlank(id, "Operation ID");
        requireNotNull(configurer, "Operation configurer");

        OperationDefImpl<T, C> def = new OperationDefImpl<>(id);
        ConfigurableDefImpl.runConfigurer(def, configurer);
        members.add(new DeclaredMember<>(ActionRef.operation(id, def), forked));

    }

    <N> void operation(String id, Class<N> contextType, MapperRef mapperRef,
                    Consumer<OperationDef<T, N>> configurer, boolean forked) {
        owner.requireConfigurerActive(verb("operation", forked));
        requireNotBlank(id, "Operation ID");
        requireNotNull(contextType, "Operation context type");
        requireNotNull(configurer, "Operation configurer");

        OperationDefImpl<T, N> def = new OperationDefImpl<>(id, contextType);
        ConfigurableDefImpl.runConfigurer(def, configurer);
        members.add(new DeclaredMember<>(ActionRef.operation(id, erase(def), mapperRef),
                                         forked));

    }

    private <N> void typedStep(String id, Class<N> contextType, MapperRef mapperRef,
                            Consumer<StepDef<T, N>> configurer, boolean forked) {
        owner.requireConfigurerActive(verb("step", forked));
        requireNotBlank(id, "Step ID");
        requireNotNull(contextType, "Step context type");

        StepDefImpl<T, N> def = new StepDefImpl<>(id, contextType);
        ConfigurableDefImpl.runConfigurer(def, configurer);
        members.add(new DeclaredMember<>(ActionRef.inline(id, erase(def), mapperRef), forked));

    }

    /**
     * Names the verb a declaration was written with, so the configurer guard rejects the call the
     * host actually made rather than its synchronous twin. The two spellings of one authoring form
     * differ in nothing but the flag.
     */
    private static String verb(String form, boolean forked) {
        return forked
            ? "fork" + Character.toUpperCase(form.charAt(0)) + form.substring(1)
            : form;
    }

    /**
     * Retypes a def declared against its own context so it can sit in this sequence's member list.
     * <p>
     * The member list is typed against the enclosing {@code C}, but a member that declares a
     * context runs against that one instead - the same situation a by-id reference to a component
     * with a different context is already in, and resolved the same way: the
     * {@link ResolvedContextMapping} bridges the two at dispatch, and the cast is confined to the
     * declaration site.
     */
    @SuppressWarnings("unchecked")
    private static <T, C, N, X extends ActionDefImpl<T, ?, ?>> X erase(ActionDefImpl<T, N, ?> def) {
        return (X) def;
    }

    /**
     * Returns the declared members in declaration order.
     *
     * @return an unmodifiable view of the member list
     */
    List<DeclaredMember<T, C>> members() {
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
    void visitAllMembers(Consumer<DeclaredMember<T, C>> visitor) {
        for (DeclaredMember<T, C> member : members) {
            visitor.accept(member);
            member.ref().visitNestedMembers(visitor);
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
        for (DeclaredMember<T, C> member : members) {
            member.ref().collectInlineRegistrations(sink);
        }
    }

    /**
     * Visits the def carried by every member of this sequence, and everything declared beneath it.
     *
     * @param visitor receives each def declared in this sequence
     */
    void visitDefs(Consumer<ActionDefImpl<?, ?, ?>> visitor) {
        for (DeclaredMember<T, C> member : members) {
            member.ref().visitDefs(visitor);
        }
    }

    /**
     * Records the context type each inline declaration in this sequence is written against,
     * descending into the two forms that hold members of their own.
     * <p>
     * What is recorded is the context <em>type</em> the declaration named - the type javac typed
     * its body from, and the one the registry tags it with, so a by-id reference to it is checked
     * against what it was written for. A declaration that names a context reports that one,
     * {@code Object} included: an action written against {@code Object} ignores the context, so a
     * reference to it passes through from any caller, which is the rule registered components
     * already follow. One that names none reports the enclosing sequence's.
     * <p>
     * The descent therefore runs on {@link ActionDefImpl#effectiveContext}, the same chain
     * {@code bindScopeUnder} tags with, and not on {@link ActionDefImpl#handedDownContext}: an
     * unmapped declaration naming {@code Object} is handed the enclosing object, but its members
     * are still written against {@code Object}, and recording them against a type that appears
     * nowhere in the definition is what rejects a legal reference into that subtree.
     *
     * @param scopeContext the context type this sequence's members are written against;
     *                     {@code null} is read as {@code Object}
     * @param declaringScope the key of the scope these declarations register into - the enclosing
     *                       container's, or the choice's when this is one of its branches
     * @param sink receives each inline declaration, with the scope that holds it
     */
    void collectMemberContexts(Class<?> scopeContext, String declaringScope,
                               InlineContextSink sink) {
        Class<?> effectiveScope = scopeContext != null ? scopeContext : Object.class;

        for (DeclaredMember<T, C> member : members) {
            ActionRef<T, C> ref = member.ref();
            if (ref instanceof ActionRef.ById) {
                continue;
            }

            Class<?> declared = ref.declaredContext();
            sink.accept(ref.id(), declared != null ? declared : effectiveScope, declaringScope, ref.def());

            if (ref instanceof ActionRef.Choice<T, C> choice) {
                choice.def().collectMemberContexts(
                    choice.def().effectiveContext(effectiveScope), sink);
            } else if (ref instanceof ActionRef.InlineOperation<T, C> nested) {
                nested.def().collectMemberContexts(
                    nested.def().effectiveContext(effectiveScope), sink);
            }
        }
    }

    /**
     * Build-time check over every member: that a by-id reference's context crossing is legal,
     * that a nested choice's branches are checked too, and that a forked member is not
     * silently sharing a context it cannot copy.
     *
     * @param scopeContext the enclosing context type; {@code null} is read as {@code Object}
     * @param scopeLabel names this sequence in a rejection message
     * @param contextOwner names the position whose context the members run against, which is not
     *                     always this sequence: a declaration that names no context of its own
     *                     inherits the enclosing one, and so does every branch of a choice
     * @param visibleScopes the keys of the scopes a reference from here resolves through, innermost
     *                      first
     * @param smDef the state-machine def whose component registrations the check consults
     */
    void checkRefs(Class<?> scopeContext, String scopeLabel, String contextOwner,
                   List<String> visibleScopes, StateMachineDefImpl<T> smDef) {
        Class<?> effectiveScope = scopeContext != null ? scopeContext : Object.class;

        for (DeclaredMember<T, C> member : members) {
            ActionRef<T, C> ref = member.ref();
            if (ref instanceof ActionRef.ById<T, ?> byId) {
                Class<?> componentCtx = smDef.componentContextTypeOrDefault(byId.id(),
                                                                            visibleScopes);
                byId.mapperRef().validateAgainst(effectiveScope, scopeLabel, "action",
                                                 byId.id(), componentCtx, smDef.getMapperRegistrations());
            } else if (ref instanceof ActionRef.Choice<T, C> choice) {
                Class<?> own = memberContext(ref, choice.def(), effectiveScope, scopeLabel, smDef);
                String label = scopeLabel + " > " + choice.def().defLabel();
                choice.def().checkRefs(own, label,
                                       ownerBeneath(ref.declaredContext(), own, contextOwner,
                                                    label),
                                       visibleScopes, smDef);
            } else if (ref instanceof ActionRef.InlineOperation<T, C> nested) {
                Class<?> own = memberContext(ref, nested.def(), effectiveScope, scopeLabel, smDef);
                String label = scopeLabel + " > " + nested.def().defLabel();
                nested.def().checkRefs(own, label,
                                       ownerBeneath(ref.declaredContext(), own, contextOwner,
                                                    label),
                                       visibleScopes, smDef);
            } else if (ref instanceof ActionRef.InlineDef<T, C> step) {
                // A step owns no members, so the boundary is all there is to check.
                memberContext(ref, step.def(), effectiveScope, scopeLabel, smDef);
            }

            if (member.forked()) {
                checkForkBoundary(ref, effectiveScope, contextOwner, scopeLabel);
            }
        }
    }

    /**
     * Resolves the context an inline declaration is handed, rejecting a boundary it cannot cross
     * and a registered mapper whose types do not line up with it.
     * <p>
     * The answer comes from {@link ActionDefImpl#handedDownContext}; this method adds only the
     * rejections. It is the live object that matters here - what the declaration's own members are
     * handed in turn, what a by-id reference from inside them can be given, and what a forked
     * member would share.
     */
    private Class<?> memberContext(ActionRef<T, C> ref, ActionDefImpl<T, ?, ?> def,
                                   Class<?> effectiveScope, String scopeLabel,
                                   StateMachineDefImpl<T> smDef) {
        boolean mapped = !(ref.mapperRef() instanceof MapperRef.PassThrough);
        if (mapped) {
            // A registered mapper's types are known here; an inline one's were proven by javac.
            ref.mapperRef().validateAgainst(effectiveScope, scopeLabel, "action", def.getId(),
                                            def.declaredContext(), smDef.getMapperRegistrations());
        }
        if (!def.boundaryIsLegal(effectiveScope, mapped)) {
            throw new TransfluxValidationException(
                "Context type mismatch: " + scopeLabel + " (context " + effectiveScope.getName()
                    + ") declares " + def.defLabel() + " with context "
                    + def.declaredContext().getName() + ", which it is not assignable to."
                    + " An inline declaration without a mapper runs pass-through, so its context"
                    + " must accept the enclosing one.");
        }
        return def.handedDownContext(effectiveScope, mapped);
    }

    private void reference(String verb, String id, boolean forked, AsyncRejectionPolicy policy) {
        owner.requireConfigurerActive(verb);
        members.add(new DeclaredMember<>(ActionRef.byId(id), forked, policy));
    }

    private void reference(String verb, String id, String mapperId, boolean forked,
                        AsyncRejectionPolicy policy) {
        owner.requireConfigurerActive(verb);
        requireNotBlank(id, "Action reference ID");
        requireNotBlank(mapperId, "Mapper reference ID");
        members.add(new DeclaredMember<>(ActionRef.byId(id, MapperRef.byId(mapperId)), forked,
                                         policy));
    }

    private void reference(String verb, String id, ContextMapper<C, ?> inlineMapper, boolean forked,
                        AsyncRejectionPolicy policy) {
        owner.requireConfigurerActive(verb);
        requireNotBlank(id, "Action reference ID");
        requireNotNull(inlineMapper, "Inline mapper instance");
        members.add(new DeclaredMember<>(ActionRef.byId(id, MapperRef.inline(inlineMapper)), forked,
                                         policy));
    }

    /**
     * Reports the position a nested declaration's members should blame for their context: itself
     * when it named the context they actually run against, otherwise whoever the enclosing
     * sequence was already blaming.
     * <p>
     * The test is {@code declared == own} rather than "did it declare anything", because the two
     * differ for a declaration that names {@link Object} and runs pass-through: it named a context,
     * but its members are handed the enclosing one, so the enclosing position is still what a host
     * would have to change. Restating the enclosing type is the opposite case - the declaration is
     * the nearest place the context is written, so it is the one to name.
     * <p>
     * {@code Object} never takes ownership even when it is what the enclosing position runs against,
     * which is the default a transition declaring no context gets. Naming {@code Object} says
     * nothing about what flows, so there is no context written at that position to point a host at:
     * the advice would be to declare one where declaring one unmapped is a build error, since a real
     * type cannot accept {@code Object}. The position to change is further out either way.
     */
    private static String ownerBeneath(Class<?> declared, Class<?> own, String contextOwner,
                                       String ownLabel) {
        return declared == own && own != Object.class ? ownLabel : contextOwner;
    }

    /**
     * Warns when a forked member would share the context it was declared against. Nothing is
     * rejected: a shared context may be exactly what the author intended, and the framework
     * cannot tell.
     * <p>
     * {@code contextOwner} names the position that declared the context at stake, which is what
     * the advice is actionable against - it is not necessarily where the member was written, since
     * a choice's branches, and any declaration naming no context, inherit one from further
     * out. {@code declaredIn} names the position the member was written at.
     */
    private void checkForkBoundary(ActionRef<T, C> ref, Class<?> scopeContext,
                                   String contextOwner, String declaredIn) {
        // A mapper produces the branch's own context, so there is nothing left to share.
        if (!(ref.mapperRef() instanceof MapperRef.PassThrough)
                || scopeContext == Void.class
                || ForkableContext.class.isAssignableFrom(scopeContext)) {
            return;
        }

        if (scopeContext == Object.class) {
            Loggers.BUILD_VALIDATION.warn(
                "Forked member may share the enclosing context; no context type is declared where"
                    + " it runs, so forkability cannot be checked - declare one on the position"
                    + " that owns it, implement ForkableContext, or map at the call site,"
                    + " contextOwner={}, declaredIn={}, actionId={}",
                contextOwner, declaredIn, ref.id());
            return;
        }

        Loggers.BUILD_VALIDATION.warn(
            "Forked member shares the enclosing context; implement ForkableContext or map at the"
                + " call site, contextOwner={}, declaredIn={}, actionId={}, contextType={}",
            contextOwner, declaredIn, ref.id(), scopeContext.getName());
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
        for (DeclaredMember<T, C> member : members) {
            ActionRef<T, C> ref = member.ref();
            // A mapper produces the member's own context, so there is nothing left to share.
            if (!(ref.mapperRef() instanceof MapperRef.PassThrough)
                    || scopeContext == Void.class
                    || ForkableContext.class.isAssignableFrom(scopeContext)) {
                continue;
            }

            if (scopeContext == Object.class) {
                Loggers.BUILD_VALIDATION.warn(
                    "Async action may share the transition's context; the transition declares no"
                        + " context type, so forkability cannot be checked - declare one, implement"
                        + " ForkableContext, or map at the call site, transitionId={}, actionId={}",
                    transitionId, ref.id());
            } else {
                Loggers.BUILD_VALIDATION.warn(
                    "Async action shares the transition's context; implement ForkableContext or map"
                        + " at the call site, transitionId={}, actionId={}, contextType={}",
                    transitionId, ref.id(), scopeContext.getName());
            }
        }
    }

    /**
     * A member as declared: the reference itself, and whether the declaring verb was an
     * asynchronous one.
     * <p>
     * The flag rides beside the reference rather than inside it because forking is a property of
     * the call site, exactly as the call-site mapper is - the same registered action is forked at
     * one position and run in line at another.
     *
     * @param ref the member reference
     * @param forked whether this position hands the member to the executor
     * @param policy what a refused hand-over does, when this position said so; {@code null} when it
     *               did not, leaving the referenced def and then the state machine to answer. Only
     *               a by-id fork can carry one - an inline declaration is its own def
     * @param <T> the entity type the surrounding state machine manages
     * @param <C> the host-supplied context type carried through transition execution
     */
    record DeclaredMember<T, C>(ActionRef<T, C> ref, boolean forked, AsyncRejectionPolicy policy) {

        DeclaredMember(ActionRef<T, C> ref, boolean forked) {
            this(ref, forked, null);
        }
    }
}
