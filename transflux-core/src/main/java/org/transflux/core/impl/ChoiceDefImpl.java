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
import org.transflux.core.action.BranchDef;
import org.transflux.core.action.ChoiceDef;
import org.transflux.core.action.DefaultBranchDef;
import org.transflux.core.action.NoMatchBehavior;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import static org.transflux.core.Preconditions.requireNotBlank;
import static org.transflux.core.Preconditions.requireNotNull;

/**
 * Implementation of {@link ChoiceDef}.
 *
 * <p>Holds the choice's branches and optional default branch in declaration order. The
 * branches are validated at build time, not at configurer return — the configurer surface is
 * permissive and validation is centralized in {@link #buildBound}.
 *
 * <p><b>Building takes two passes.</b> {@link #buildBound} validates the shape,
 * resolves the branch conditions and produces the {@link BoundAction}; {@link #bindMembers}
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
    extends ActionDefImpl<T, C, ChoiceDef<T, C>> implements ChoiceDef<T, C> {

    private final List<BranchDefImpl<T, C>> branches = new ArrayList<>();
    private DefaultBranchDefImpl<T, C> defaultBranch;
    private NoMatchBehavior noMatchBehavior = NoMatchBehavior.WARN;
    private final SiblingIds siblings;

    ChoiceDefImpl(String id, Class<C> declaredContextType) {
        this(id, declaredContextType, null);
    }

    private ChoiceDefImpl(String id, Class<C> declaredContextType, ConfigurableDefImpl parent) {
        super(id, "choice", "Choice ID", declaredContextType, parent);
        this.siblings = new SiblingIds(positionLabel());
    }

    /**
     * Declares a choice in place, which takes the enclosing context and is named by its position.
     *
     * @param id the choice id
     * @param parent the def whose sequence declares it
     * @param <T> the entity type
     * @param <C> the enclosing context type
     *
     * @return the def
     */
    static <T, C> ChoiceDefImpl<T, C> inPlace(String id, ConfigurableDefImpl parent) {
        return new ChoiceDefImpl<>(id, null, parent);
    }

    @Override
    public ChoiceDef<T, C> branch(String branchId, Consumer<BranchDef<T, C>> configurer) {
        requireConfigurerActive("branch");
        requireNotBlank(branchId, "Branch ID");
        requireNotNull(configurer, "Branch configurer");
        requireBranchIdFree(branchId);
        BranchDefImpl<T, C> branch = new BranchDefImpl<>(branchId, siblings, this);
        ConfigurableDefImpl.runConfigurer(branch, configurer);
        // Checked again: the branch's configurer may have declared the same id on the choice it captured.
        requireBranchIdFree(branchId);
        branches.add(branch);
        return this;
    }

    @Override
    public ChoiceDef<T, C> defaultBranch(Consumer<DefaultBranchDef<T, C>> configurer) {
        requireConfigurerActive("defaultBranch");
        requireNotNull(configurer, "Default branch configurer");
        if (this.defaultBranch != null) {
            throw new TransfluxValidationException(
                "Default branch is already declared on " + positionLabel());
        }
        DefaultBranchDefImpl<T, C> branch = new DefaultBranchDefImpl<>(siblings, this);
        ConfigurableDefImpl.runConfigurer(branch, configurer);
        this.defaultBranch = branch;
        return this;
    }

    @Override
    public ChoiceDef<T, C> withNoMatchBehavior(NoMatchBehavior behavior) {
        requireConfigurerActive("withNoMatchBehavior");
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
     * @param enclosingContext the enclosing operation's context type
     * @param validator the build's validator, which reads the registrations the check consults
     */
    @Override
    void checkRefs(Class<?> enclosingContext, DefinitionValidator<T> validator) {
        for (BranchDefImpl<T, C> branch : branches) {
            branch.checkRefs(enclosingContext, validator);
        }
        if (defaultBranch != null) {
            defaultBranch.checkRefs(enclosingContext, validator);
        }
    }

    /**
     * Second build pass: binds every branch member and installs the bound members on the executable
     * built by the first pass.
     *
     * @param build the build in progress, holding this choice's executable
     *
     * @throws TransfluxValidationException if a branch names an id no registered action carries,
     *         or if no executable was built for this choice
     */
    @Override
    void bindMembers(BuildContext<T> build) {
        ChoiceExecutable<T, C> executable = build.executableOf(this);
        if (executable == null) {
            throw new TransfluxValidationException(
                positionLabel() + " has no executable; state-machine construction did not build it");
        }

        List<ResolvedBranch<T, C>> resolved = new ArrayList<>(branches.size());
        for (int i = 0; i < branches.size(); i++) {
            BranchDefImpl<T, C> branch = branches.get(i);
            resolved.add(new ResolvedBranch<>(
                executable.conditions().get(i),
                branch.sequenceSink().bindMembers(build)));
        }

        List<BoundMember<T, C>> defaultMembers = defaultBranch == null ? null
            : defaultBranch.sequenceSink().bindMembers(build);

        executable.bind(resolved, defaultMembers);
    }

    /**
     * First build pass: validates this choice's shape, resolves each branch's condition, and
     * produces the {@link BoundAction} whose executable runs the matching branch
     * against the supplied transition view. The branch members are filled in later, by
     * {@link #bindMembers}. The branch conditions resolve against the build's registered conditions,
     * as the loop does.
     *
     * @param build the build in progress, which keeps the executable for {@link #bindMembers}
     *
     * @return the bound action wrapping this choice's executable, carrying
     *         {@link ActionKind#CHOICE}
     *
     * @throws TransfluxValidationException if validation rules on the choice, its
     *         branches, or the default branch are violated, if any condition descriptor
     *         cannot be resolved
     */
    @Override
    BoundAction<T, C> buildBound(BuildContext<T> build) {
        Map<String, BoundCondition<T, C>> conditionRegistry = build.conditions();

        if (branches.isEmpty()) {
            throw new TransfluxValidationException(positionLabel() + " must declare at least one branch");
        }

        List<BoundCondition<T, C>> conditions = new ArrayList<>(branches.size());
        for (BranchDefImpl<T, C> branch : branches) {
            if (branch.getDescriptor() == null) {
                throw new TransfluxValidationException(
                    branch.positionLabel() + " must declare a condition");
            }
            if (branch.getMembers().isEmpty()) {
                throw new TransfluxValidationException(
                    branch.positionLabel() + " must declare at least one action");
            }

            conditions.add(ConditionResolver.resolve(branch.getDescriptor(), conditionRegistry, build.evaluator()));
        }

        if (defaultBranch != null && defaultBranch.getMembers().isEmpty()) {
            throw new TransfluxValidationException(
                defaultBranch.positionLabel() + " must declare at least one action");
        }

        // A fresh executable per build: the members a later pass installs belong to the machine
        // being built, so an earlier machine's choice keeps the members it was built with.
        ChoiceExecutable<T, C> executable = new ChoiceExecutable<>(noMatchBehavior, conditions);
        build.putExecutable(this, executable);
        return new BoundAction<>(getId(), executable, ActionKind.CHOICE, buildBoundListeners(build),
                                 buildCompensationRouter(), buildLoop(build));
    }

    @Override
    void collectMemberContexts(Class<?> enclosingContext, BiConsumer<ActionDefImpl<?, ?, ?>, Class<?>> sink) {
        for (BranchDefImpl<T, C> branch : branches) {
            branch.sequenceSink().collectMemberContexts(enclosingContext, sink);
        }
        if (defaultBranch != null) {
            defaultBranch.sequenceSink().collectMemberContexts(enclosingContext, sink);
        }
    }

    private void requireBranchIdFree(String branchId) {
        for (BranchDefImpl<T, C> existing : branches) {
            if (existing.getId().equals(branchId)) {
                throw new TransfluxValidationException(
                    "Branch ID '" + branchId + "' is already declared on " + positionLabel());
            }
        }
    }
}
