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
import org.transflux.core.action.OperationDef;
import org.transflux.core.exception.TransfluxValidationException;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Implementation of {@link OperationDef}.
 * <p>
 * Holds the container's member references in declaration order. Building is two passes:
 * {@link #buildBound} produces the {@link BoundAction}, and
 * {@link #bindMembers} binds the members afterwards. They cannot be one pass for a
 * registered container: a member may name another registration, built in the same pass, so members
 * bind only once every registration is in the registry.
 *
 * @param <T> the entity type the surrounding state machine manages
 * @param <C> the host-supplied context type carried through transition execution
 */
final class OperationDefImpl<T, C>
    extends ActionDefImpl<T, C, OperationDef<T, C>>
    implements OperationDef<T, C>, ActionSequenceDelegate<T, C, OperationDef<T, C>> {

    private final ActionSequenceSink<T, C> members;

    OperationDefImpl(String id, Class<C> declaredContextType) {
        this(id, "operation", declaredContextType, false, null, null);
    }

    private OperationDefImpl(String id, String kind, Class<C> declaredContextType, boolean asyncActions,
                             SiblingIds siblings, ConfigurableDefImpl parent) {
        super(id, kind, "Operation ID", declaredContextType, parent);
        this.members = new ActionSequenceSink<>(this, siblings != null ? siblings : new SiblingIds(positionLabel()),
                                                asyncActions);
    }

    /**
     * Declares an operation in place, which takes the enclosing context and is named by its position.
     *
     * @param id the operation id
     * @param parent the def whose sequence declares it
     * @param <T> the entity type
     * @param <C> the enclosing context type
     *
     * @return the def
     */
    static <T, C> OperationDefImpl<T, C> inPlace(String id, ConfigurableDefImpl parent) {
        return new OperationDefImpl<>(id, "operation", null, false, null, parent);
    }

    /**
     * Creates the member list a transition runs as its body. It is an ordinary container in every
     * respect the build cares about - one executor, the same member grammar - and differs only in
     * what it calls itself: the transition's id under the kind {@code transition}, so every
     * diagnostic reads {@code transition 't'} rather than naming a container the author never wrote.
     *
     * <p>The body claims no id of its own: it is registered nowhere, so nothing can name it and it
     * can lie on no cycle, and a transition and an action may share a name.
     *
     * @param transitionId the enclosing transition's id
     * @param siblings the ids under the transition, shared with its async actions, whose paths
     *                 start at the same root
     * @param <T> the entity type the surrounding state machine manages
     * @param <C> the transition's context type
     *
     * @return the body
     */
    static <T, C> OperationDefImpl<T, C> transitionBody(String transitionId, SiblingIds siblings) {
        return new OperationDefImpl<>(transitionId, "transition", null, false, siblings, null);
    }

    /**
     * Creates the member list a transition runs as its async actions. It is built exactly as the
     * body is and differs in its kind alone, which gives it a label of its own -
     * {@code async actions of transition 't'} - and marks it as a list nothing waits for.
     *
     * @param transitionId the enclosing transition's id
     * @param siblings the ids under the transition, shared with its body
     * @param <T> the entity type the surrounding state machine manages
     * @param <C> the transition's context type
     *
     * @return the async actions' member list
     */
    static <T, C> OperationDefImpl<T, C> transitionAsyncActions(String transitionId, SiblingIds siblings) {
        return new OperationDefImpl<>(transitionId, "async actions of transition", null, true, siblings, null);
    }

    /**
     * Returns the members a container's bound action runs, as bound. A transition's async actions
     * are run one member at a time, each its own unit, rather than through the executor.
     *
     * @param container a bound action this class built
     * @param <T> the entity type
     * @param <C> the container's context type
     *
     * @return the bound members, in declaration order
     */
    static <T, C> List<CompositeMember<T, C>> boundMembers(BoundAction<T, C> container) {
        return ((CompositeOperationExecutor<T, C>) container.action()).members;
    }

    /**
     * Reports whether anything was declared here. A transition whose body is empty has no action
     * at all, which is a legal definition, so the body has to be able to say so.
     *
     * @return whether at least one member is declared
     */
    boolean hasMembers() {
        return !members.members().isEmpty();
    }

    @Override
    public ActionSequenceSink<T, C> sequenceSink() {
        return members;
    }

    @Override
    public OperationDef<T, C> sequenceSelf() {
        return this;
    }

    /**
     * Returns this container's members in declaration order.
     *
     * @return an unmodifiable view of the member list
     */
    List<ActionRef<T, C>> getMembers() {
        return members.members();
    }

    /**
     * Returns the ids of every by-id reference in this container's subtree - the candidate edges
     * for the cycle-detection pass. A reference to an imperative action cannot close a cycle
     * (it binds no children), so the caller narrows this list to ids that name a declarative
     * registration before walking it.
     *
     * <p>The walk descends into a choice's branches and into containers declared in place, because a
     * member there dispatches through the same path a direct member does and can close the same
     * cycle. It is over-approximate: it does not reason about which branch is selectable, just as it
     * does not reason about whether a container is ever reached.
     *
     * @return the referenced ids in declaration order
     */
    @Override
    List<String> ownByIdReferenceIds() {
        List<String> ids = new ArrayList<>();
        members.visitAllMembers(member -> {
            if (member instanceof ActionRef.ById<T, C> r) {
                ids.add(r.id());
            }
        });
        return Collections.unmodifiableList(ids);
    }

    /**
     * Visits every member in this container's subtree, in declaration order.
     *
     * @param visitor receives each member
     */
    void visitMembers(Consumer<ActionRef<T, C>> visitor) {
        members.visitAllMembers(visitor);
    }

    /**
     * Produces the {@link BoundAction} carrying this container's executor, listeners and
     * compensation table. The members it will iterate are installed by
     * {@link #bindMembers}; until then the executor holds none.
     *
     * @param build the build in progress, which keeps the executor for {@link #bindMembers}
     *
     * @return the bound operation
     *
     * @throws TransfluxValidationException if the container has no members
     */
    @Override
    BoundAction<T, C> buildBound(BuildContext<T> build) {
        if (members.members().isEmpty()) {
            throw new TransfluxValidationException(
                positionLabel() + " has no members; call run(...), step(...), operation(...) or choice(...)"
                    + " at least once before build");
        }

        // A fresh executor per build: the members a later pass installs belong to the machine
        // being built, so an earlier machine's container keeps the members it was built with.
        CompositeOperationExecutor<T, C> executor = new CompositeOperationExecutor<>();
        build.putExecutor(this, executor);

        return new BoundAction<>(getId(), executor, ActionKind.OPERATION, buildBoundListeners(build),
                                 buildCompensationRouter(), buildLoop(build));
    }

    @Override
    void visitDefs(Consumer<ActionDefImpl<?, ?, ?>> visitor) {
        super.visitDefs(visitor);
        members.visitDefs(visitor);
    }

    @Override
    void checkRefs(Class<?> scopeContext, DefinitionValidator<T> validator) {
        members.checkRefs(scopeContext, validator);
    }

    /**
     * Binds every member and installs them on the executor.
     *
     * @param registered the state machine's registrations
     * @param build the build in progress, holding this operation's executor
     *
     * @throws TransfluxValidationException if a referenced id names no registered action
     */
    @Override
    void bindMembers(Registry<T> registered, BuildContext<T> build) {
        CompositeOperationExecutor<T, C> executor = build.executorOf(this);
        if (executor == null) {
            throw new TransfluxValidationException(
                positionLabel() + " has no executor; state-machine construction did not build it");
        }

        executor.bind(members.bindMembers(registered, build));
    }

    @Override
    void collectMemberContexts(Class<?> scopeContext, BiConsumer<ActionDefImpl<?, ?, ?>, Class<?>> sink) {
        members.collectMemberContexts(scopeContext, sink);
    }

    /**
     * Runs the members, in order, each through {@link CompositeMember#dispatch}.
     * <p>
     * The members arrive after construction, since binding them is a later pass.
     */
    private static final class CompositeOperationExecutor<T, C> implements Executable<T, C> {
        private List<CompositeMember<T, C>> members;

        void bind(List<CompositeMember<T, C>> members) {
            this.members = members;
        }

        @Override
        public void execute(T entity, C context, LiveExecution<T, C> execution) {
            for (CompositeMember<T, C> member : members) {
                member.dispatch(execution, context);
            }
        }
    }

}
