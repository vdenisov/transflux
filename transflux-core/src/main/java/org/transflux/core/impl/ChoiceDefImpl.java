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
import org.transflux.core.exception.TransfluxNoMatchException;
import org.transflux.core.exception.TransfluxValidationException;
import org.transflux.core.action.BranchDef;
import org.transflux.core.action.ChoiceDef;
import org.transflux.core.action.DefaultBranchDef;
import org.transflux.core.action.NoMatchBehavior;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import static org.transflux.core.Preconditions.requireNotBlank;
import static org.transflux.core.Preconditions.requireNotNull;

/**
 * Implementation of {@link ChoiceDef}.
 *
 * <p>Holds the choice's branches and optional default branch in declaration order. The
 * branches are validated at build time, not at configurer return — the configurer surface is
 * permissive and validation is centralized in {@link #buildBoundAction(Map)}.
 *
 * <p><b>Building takes two passes.</b> {@link #buildBoundAction(Map)} validates the shape,
 * resolves the branch conditions and produces the {@link BoundAction}; {@link #bindBranchMembers}
 * then binds the branch members and installs them. They are separate because a registered choice is
 * built with every other registration, and its members may name any of them. A branch member that
 * names an unknown id therefore fails the build rather than the first execution that reaches that
 * branch; its pass-through context compatibility is checked earlier still, by {@link #checkRefs}.
 *
 * <p>Every branch shares one {@link SiblingIds}: a branch adds no segment to a path, so what any
 * of them declares in place is named under the choice.
 *
 * @param <T> the entity type the surrounding state machine manages
 * @param <C> the host-supplied context type carried through transition execution
 */
final class ChoiceDefImpl<T, C>
    extends ActionDefImpl<T, C, ChoiceDefImpl<T, C>> implements ChoiceDef<T, C> {

    private final List<BranchDefImpl<T, C>> branches = new ArrayList<>();
    private DefaultBranchDefImpl<T, C> defaultBranch;
    private NoMatchBehavior noMatchBehavior = NoMatchBehavior.WARN;
    private ChoiceBranchExecutor<T, C> executor;

    /**
     * Seeded by {@link #setBoundConditions} so {@link #buildBound()} can resolve the branch
     * conditions; the hook takes no arguments.
     */
    private Map<String, BoundCondition<T, C>> boundConditions;

    private final SiblingIds siblings;

    ChoiceDefImpl(String id) {
        this(id, null);
    }

    ChoiceDefImpl(String id, Class<C> declaredContextType) {
        super(id, "choice", "Choice ID", declaredContextType);
        this.siblings = new SiblingIds(defLabel());
    }

    NoMatchBehavior getNoMatchBehavior() {
        return noMatchBehavior;
    }

    @Override
    public ChoiceDef<T, C> branch(String branchId, Consumer<BranchDef<T, C>> configurer) {
        requireConfigurerActive("branch");
        requireNotBlank(branchId, "Branch ID");
        requireNotNull(configurer, "Branch configurer");
        for (BranchDefImpl<T, C> existing : branches) {
            if (existing.getBranchId().equals(branchId)) {
                throw new TransfluxValidationException(
                    "Branch ID '" + branchId + "' is already declared on choice '" + getId() + "'");
            }
        }
        BranchDefImpl<T, C> branch = new BranchDefImpl<>(branchId, siblings);
        ConfigurableDefImpl.runConfigurer(branch, configurer);
        branches.add(branch);
        return this;
    }

    @Override
    public ChoiceDef<T, C> defaultBranch(Consumer<DefaultBranchDef<T, C>> configurer) {
        requireConfigurerActive("defaultBranch");
        requireNotNull(configurer, "Default branch configurer");
        if (this.defaultBranch != null) {
            throw new TransfluxValidationException(
                "Default branch is already declared on choice '" + getId() + "'");
        }
        DefaultBranchDefImpl<T, C> branch = new DefaultBranchDefImpl<>(siblings);
        ConfigurableDefImpl.runConfigurer(branch, configurer);
        this.defaultBranch = branch;
        return this;
    }

    @Override
    public ChoiceDef<T, C> onNoMatch(NoMatchBehavior behavior) {
        requireConfigurerActive("onNoMatch");
        requireNotNull(behavior, "No-match behavior");
        this.noMatchBehavior = behavior;
        return this;
    }

    /**
     * Build-time hook: visits this choice and every action declared inside its branches.
     *
     * @param visitor receives each def in the subtree, this one included
     */
    @Override
    void visitDefs(Consumer<ActionDefImpl<?, ?, ?>> visitor) {
        super.visitDefs(visitor);

        for (BranchDefImpl<T, C> branch : branches) {
            branch.visitDefs(visitor);
        }
        if (defaultBranch != null) {
            defaultBranch.visitDefs(visitor);
        }
    }

    /**
     * Returns the ids this choice reaches by reference, across every branch and the default
     * one - its outgoing edges for cycle detection.
     *
     * @return the referenced ids in declaration order
     */
    @Override
    List<String> ownByIdReferenceIds() {
        List<String> ids = new ArrayList<>();
        visitBranchMembers(member -> {
            if (member instanceof ActionRef.ById<T, C> byId) {
                ids.add(byId.id());
            }
        });
        return Collections.unmodifiableList(ids);
    }

    /**
     * Visits every member of every branch, and the default branch's, recursing into any
     * choice nested inside one.
     *
     * @param visitor receives each member, in declaration order
     */
    void visitBranchMembers(Consumer<ActionRef<T, C>> visitor) {
        for (BranchDefImpl<T, C> branch : branches) {
            branch.visitMembers(visitor);
        }
        if (defaultBranch != null) {
            defaultBranch.visitMembers(visitor);
        }
    }

    /**
     * Build-time hook: runs the shared member check over every branch, exactly as the enclosing
     * operation runs it over its own members.
     *
     * @param scopeContext the enclosing operation's context type
     * @param ownLabel this choice's own full position label; each branch label extends it,
     *                 so a message locates the branch rather than only naming it
     * @param smDef the state-machine def whose component registrations the check consults
     */
    @Override
    void checkRefs(Class<?> scopeContext, String ownLabel, StateMachineDefImpl<T> smDef) {
        Class<?> effectiveScope = scopeContext != null ? scopeContext : Object.class;

        for (BranchDefImpl<T, C> branch : branches) {
            branch.checkRefs(effectiveScope,
                             branchLabel(ownLabel, "branch '" + branch.getBranchId() + "'"), smDef);
        }
        if (defaultBranch != null) {
            defaultBranch.checkRefs(effectiveScope, branchLabel(ownLabel, "default branch"), smDef);
        }
    }

    /**
     * Second build pass: binds every branch member and installs the bound members on the executor
     * built by the first pass.
     *
     * @param registered the state machine's registrations
     * @param ownLabel this choice's own full position label; each branch label extends it
     *
     * @throws TransfluxValidationException if a branch names an id no registered action carries,
     *         or if no executor was built for this choice
     */
    void bindBranchMembers(Registry<T> registered, String ownLabel) {
        if (executor == null) {
            throw new TransfluxValidationException(
                "Choice '" + getId()
                    + "' has no executor; state-machine construction did not build it");
        }

        List<ResolvedBranch<T, C>> resolved = new ArrayList<>(branches.size());
        for (int i = 0; i < branches.size(); i++) {
            BranchDefImpl<T, C> branch = branches.get(i);
            resolved.add(new ResolvedBranch<>(
                branch.getBranchId(),
                executor.conditions.get(i),
                branch.sequenceSink().bindMembers(
                    registered, branchLabel(ownLabel, "branch '" + branch.getBranchId() + "'"))));
        }

        List<CompositeMember<T, C>> defaultMembers = defaultBranch == null ? null
            : defaultBranch.sequenceSink().bindMembers(registered, branchLabel(ownLabel, "default branch"));

        executor.bind(resolved, defaultMembers);
    }

    /**
     * First build pass: validates this choice's shape, resolves each branch's condition, and
     * produces the {@link BoundAction} whose executable runs the matching branch
     * against the supplied transition view. The branch members are filled in later, by
     * {@link #bindBranchMembers}.
     *
     * @param conditionRegistry the resolved state-machine condition registry, used to bind
     *                          each branch's condition descriptor
     *
     * @return the bound action wrapping this choice's executor, carrying
     *         {@link ActionKind#CHOICE}
     *
     * @throws TransfluxValidationException if validation rules on the choice, its
     *         branches, or the default branch are violated, or if any condition descriptor
     *         cannot be resolved
     */
    BoundAction<T, C> buildBoundAction(Map<String, BoundCondition<T, C>> conditionRegistry) {
        requireNotNull(conditionRegistry, "Condition registry");

        if (branches.isEmpty()) {
            throw new TransfluxValidationException(
                "Choice '" + getId() + "' must declare at least one branch");
        }

        Set<String> seen = new HashSet<>();
        List<BoundCondition<T, C>> conditions = new ArrayList<>(branches.size());
        for (int i = 0; i < branches.size(); i++) {
            BranchDefImpl<T, C> branch = branches.get(i);
            if (!seen.add(branch.getBranchId())) {
                throw new TransfluxValidationException(
                    "Branch ID '" + branch.getBranchId()
                        + "' is duplicated on choice '" + getId() + "'");
            }
            if (branch.getDescriptor() == null) {
                throw new TransfluxValidationException(
                    "Branch '" + branch.getBranchId() + "' on choice '" + getId()
                        + "' must declare a condition");
            }
            if (branch.getMembers().isEmpty()) {
                throw new TransfluxValidationException(
                    "Branch '" + branch.getBranchId() + "' on choice '" + getId()
                        + "' must declare at least one action");
            }

            String path = "choice:" + getId() + ":branch[" + i + "]";
            conditions.add(ConditionResolver.resolve(branch.getDescriptor(), conditionRegistry, path,
                conditionEvaluator()));
        }

        if (defaultBranch != null && defaultBranch.getMembers().isEmpty()) {
            throw new TransfluxValidationException(
                "Default branch on choice '" + getId() + "' must declare at least one action");
        }

        // A fresh executor per build: the members a later pass installs belong to the machine
        // being built, so an earlier machine's choice keeps the members it was built with.
        this.executor = new ChoiceBranchExecutor<>(noMatchBehavior, conditions);
        return new BoundAction<>(getId(), executor, ActionKind.CHOICE, buildBoundListeners(),
                                 buildCompensationRouter());
    }

    /**
     * Names one branch as a position in the definition tree: the enclosing position, then this
     * choice, then the branch. A nested choice extends the same chain, so a message
     * locates a branch rather than only naming it.
     */
    private String branchLabel(String ownLabel, String branchPart) {
        return ownLabel + " > " + branchPart;
    }

    @Override
    BoundAction<T, C> buildBound() {
        if (boundConditions == null) {
            throw new TransfluxValidationException(
                "Choice '" + getId()
                    + "' has no condition registry; state-machine construction did not seed it");
        }
        return buildBoundAction(boundConditions);
    }

    /**
     * Seeds the resolved condition registry the branch conditions bind against, before
     * {@link #buildBound()} runs.
     *
     * @param conditionRegistry the state machine's registered conditions
     */
    @SuppressWarnings("unchecked")
    void setBoundConditions(Map<String, ? extends BoundCondition<T, ?>> conditionRegistry) {
        this.boundConditions = (Map<String, BoundCondition<T, C>>) conditionRegistry;
    }

    @Override
    void collectMemberContexts(Class<?> scopeContext, BiConsumer<ActionDefImpl<?, ?, ?>, Class<?>> sink) {
        Class<?> effectiveScope = scopeContext != null ? scopeContext : Object.class;
        for (BranchDefImpl<T, C> branch : branches) {
            branch.sequenceSink().collectMemberContexts(effectiveScope, sink);
        }
        if (defaultBranch != null) {
            defaultBranch.sequenceSink().collectMemberContexts(effectiveScope, sink);
        }
    }

    @Override
    void bindMembers(Registry<T> registered, String positionLabel) {
        bindBranchMembers(registered, positionLabel);
    }

    /**
     * Framework-built executor that evaluates the choice's branches in declaration
     * order and dispatches the first matching branch's members through the central action
     * runner.
     * <p>
     * The branch conditions arrive with the executor; the members are installed afterwards by
     * {@link #bindBranchMembers}, once every registration is built.
     * Both are in place before any execution — the machine is not handed to a host until its
     * constructor returns.
     */
    private static final class ChoiceBranchExecutor<T, C> implements Executable<T, C> {
        private final List<BoundCondition<T, C>> conditions;

        /**
         * Captured at construction, not read from the def at dispatch - the class is static so
         * that it cannot be: an earlier machine must keep what it was built with.
         */
        private final NoMatchBehavior noMatchBehavior;

        private List<ResolvedBranch<T, C>> resolvedBranches;
        private List<CompositeMember<T, C>> defaultMembers;

        ChoiceBranchExecutor(NoMatchBehavior noMatchBehavior, List<BoundCondition<T, C>> conditions) {
            this.noMatchBehavior = noMatchBehavior;
            this.conditions = conditions;
        }

        void bind(List<ResolvedBranch<T, C>> resolvedBranches, List<CompositeMember<T, C>> defaultMembers) {
            this.resolvedBranches = resolvedBranches;
            this.defaultMembers = defaultMembers;
        }

        @Override
        public void execute(T entity, C context, ExecutingTransitionImpl<T, C> view) {
            for (ResolvedBranch<T, C> branch : resolvedBranches) {
                if (branch.condition().evaluate(BoundCondition.Role.BRANCH, entity, context,
                                                view.asReadOnly())) {
                    dispatchMembers(branch.members(), view);
                    return;
                }
            }

            if (defaultMembers != null) {
                dispatchMembers(defaultMembers, view);
                return;
            }

            // The path, not the id: a registered choice runs at every call site that reaches it, and
            // an id declared in place is unique only beneath its parent.
            switch (noMatchBehavior) {
                case ERROR -> throw new TransfluxNoMatchException(view.currentPath());
                case WARN -> Loggers.EXECUTION_CONDITION.warn(
                    "Choice matched no branch and has no default, actionPath={}", view.currentPath());
                case SILENT -> { /* skip silently */ }
            }
        }

        private void dispatchMembers(List<CompositeMember<T, C>> members, ExecutingTransitionImpl<T, C> view) {
            for (CompositeMember<T, C> member : members) {
                member.dispatch(view);
            }
        }
    }
}
