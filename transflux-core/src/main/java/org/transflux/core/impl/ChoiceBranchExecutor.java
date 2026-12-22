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

import org.transflux.core.action.NoMatchBehavior;
import org.transflux.core.exception.TransfluxNoMatchException;

import java.util.List;

/**
 * What a choice runs: its branches' conditions in declaration order, and the members of the first
 * that holds - or of the default branch, or its no-match behaviour when there is none. The branch
 * conditions arrive with the executor and the members are installed by a later build pass; both are
 * in place before the machine is handed to a host.
 *
 * @param <T> the entity type the surrounding state machine manages
 * @param <C> the context type the choice runs against
 */
final class ChoiceBranchExecutor<T, C> implements Executable<T, C> {
    private final List<BoundCondition<T, C>> conditions;

    // Captured at construction rather than read from the def at dispatch: an earlier machine keeps what it was built with.
    private final NoMatchBehavior noMatchBehavior;

    private List<ResolvedBranch<T, C>> branches;
    private List<CompositeMember<T, C>> defaultMembers;

    ChoiceBranchExecutor(NoMatchBehavior noMatchBehavior, List<BoundCondition<T, C>> conditions) {
        this.noMatchBehavior = noMatchBehavior;
        this.conditions = conditions;
    }

    void bind(List<ResolvedBranch<T, C>> branches, List<CompositeMember<T, C>> defaultMembers) {
        this.branches = branches;
        this.defaultMembers = defaultMembers;
    }

    /** @return the branch conditions, in declaration order, which the second pass pairs with the members */
    List<BoundCondition<T, C>> conditions() {
        return conditions;
    }

    /** @return the bound branches, in declaration order */
    List<ResolvedBranch<T, C>> branches() {
        return branches;
    }

    /** @return the default branch's bound members, or {@code null} when the choice declared none */
    List<CompositeMember<T, C>> defaultMembers() {
        return defaultMembers;
    }

    /** @return what the choice does when no branch holds and it declared no default */
    NoMatchBehavior noMatchBehavior() {
        return noMatchBehavior;
    }

    @Override
    public void execute(T entity, C context, LiveExecution<T, C> execution) {
        for (ResolvedBranch<T, C> branch : branches) {
            if (branch.condition().evaluate(BoundCondition.Role.BRANCH, entity, context, execution.asReadOnly())) {
                dispatchMembers(branch.members(), execution, context);
                return;
            }
        }

        if (defaultMembers != null) {
            dispatchMembers(defaultMembers, execution, context);
            return;
        }

        // The path, not the id: a registered choice runs at every call site that reaches it, and
        // an id declared in place is unique only beneath its parent.
        switch (noMatchBehavior) {
            case ERROR -> throw new TransfluxNoMatchException(execution.currentPath());
            case WARN -> Loggers.EXECUTION_CONDITION.warn(
                "Choice matched no branch and has no default, actionPath={}", execution.currentPath());
            case SILENT -> { /* skip silently */ }
        }
    }

    private static <T, C> void dispatchMembers(List<CompositeMember<T, C>> members, LiveExecution<T, C> execution,
                                               C context) {
        for (CompositeMember<T, C> member : members) {
            member.dispatch(execution, context);
        }
    }
}
