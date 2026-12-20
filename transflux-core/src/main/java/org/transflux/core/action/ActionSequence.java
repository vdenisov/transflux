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

import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;

/**
 * An ordered list of action positions, and the grammar for filling one.
 * <p>
 * Five things in the DSL hold such a list - a declarative container, a choice's branch, its
 * default branch, a transition's body and a transition's async actions - and every one of them
 * admits the same ways of naming an action. What differs between them is what the enclosing thing
 * <em>is</em>, not what a member may be: a container is also an action, so it carries an id, a
 * context type, compensation and listeners; a branch belongs to its choice and carries a condition
 * instead; a transition carries its states, conditions, triggers and the state commit, and is not
 * an action at all.
 *
 * <p><b>Members come in two shapes, and the verb says which.</b> {@link #run(String) run(id)}
 * <em>references</em> an action visible in the enclosing lexical scope - registered on the state
 * machine, or declared inline inside the enclosing container. It makes no claim about how that
 * action was authored, because that is a property of its registration rather than of this call
 * site. {@link #step(String, Step) step(id, step)} <em>declares</em> a new action at this
 * position, and there the form is being chosen here, so the verb names it.
 *
 * <p><b>Member context.</b> An action declared in place runs against the enclosing context
 * {@code C}. An action that needs a context of its own is registered with that type and
 * referenced: {@link #run(String) run(id)} hands the context over as it is, which requires the
 * callee's type to accept it, and the mapping forms build the callee's context at the call from
 * the entity and this context, optionally writing results back. The build pipeline validates that
 * pass-through crossings are assignment-compatible and that a registered mapper's parent and child
 * types line up with the call site.
 *
 * @param <T> the entity type the surrounding state machine manages
 * @param <C> the host-supplied context type the members run against
 * @param <SELF> the concrete def type, so every member form returns the type the caller is
 *               chaining on
 */
public interface ActionSequence<T, C, SELF extends ActionSequence<T, C, SELF>> {

    /**
     * Appends a reference to the action registered under {@code id}, in pass-through mode. The
     * referenced action's context type must be assignable from the enclosing context type.
     *
     * @param id the registered action id
     *
     * @return this def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is {@code null} or blank
     */
    SELF run(String id);

    /**
     * Appends a reference to the action registered under {@code id}, applying the registered
     * mapper identified by {@code mapperId} at the call boundary.
     *
     * @param id the registered action id
     * @param mapperId the registered mapper id
     *
     * @return this def for chaining
     *
     * @throws TransfluxValidationException if either argument is {@code null} or blank
     */
    SELF run(String id, String mapperId);

    /**
     * Appends a reference to the action registered under {@code id}, building its context at the
     * call with {@code mapping}.
     * <p>
     * A lambda is the form that writes nothing back - {@code run("id", (entity, c) -> child)} - and
     * a {@link ContextMapper} class is the one shared between call sites, its
     * {@link ContextMapper#mapFrom(Object, Object) mapFrom} writing back if it overrides it.
     *
     * @param id the registered action id
     * @param mapping builds the callee's context from the entity and this position's context
     *
     * @return this def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is blank or {@code mapping} is
     *         {@code null}
     */
    SELF run(String id, ContextMapper<? super T, ? super C, ?> mapping);

    /**
     * Appends a reference to the action registered under {@code id}, building its context with
     * {@code to} and writing results back with {@code from} once it returned successfully.
     *
     * @param id the registered action id
     * @param to builds the callee's context from the entity and this position's context
     * @param from writes the callee's results back into this position's context
     * @param <N> the callee's context type
     *
     * @return this def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is blank, {@code to} or {@code from} is
     *         {@code null}, or this is a transition's async actions, where nothing waits to take a
     *         write-back
     */
    <N> SELF run(String id, BiFunction<? super T, ? super C, ? extends N> to,
                 BiConsumer<? super C, ? super N> from);

    /**
     * Declares an imperative action inline at this position, from a supplied {@link Step}
     * instance. The action is registered into the scope that owns this position - the enclosing
     * container's, or the choice's when this is one of its branches - so it is visible from
     * anywhere inside that scope's subtree, including a sibling branch, and from nowhere outside
     * it. Its id must be unique across the state machine.
     * <p>
     * The step may be written against a supertype of the enclosing context - an interface the
     * context implements, or {@link Object} when it ignores the context - and is handed the
     * enclosing context as it is.
     *
     * @param id the action id; must be unique across the state machine
     * @param step the step to invoke
     *
     * @return this def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is blank or {@code step} is
     *         {@code null}
     */
    SELF step(String id, Step<? super T, ? super C> step);

    /**
     * Configurer form of the inline declaration, for a member that also wants listeners or
     * a compensation. The configurer must call {@code using(...)} to supply the body.
     *
     * @param id the action id; must be unique across the state machine
     * @param configurer callback that configures the member
     *
     * @return this def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is blank or {@code configurer} is
     *         {@code null}
     */
    SELF step(String id, Consumer<StepDef<T, C>> configurer);

    /**
     * Declares a multi-branch choice at this position - a declarative action whose ordering
     * rule is "first matching branch" rather than "all, in order".
     *
     * @param id the choice's id; must be unique across the state machine
     * @param configurer callback that declares the branches
     *
     * @return this def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is blank or {@code configurer} is
     *         {@code null}
     */
    SELF choice(String id, Consumer<ChoiceDef<T, C>> configurer);

    /**
     * Declares a nested sequence at this position - an operation, declared in place rather than
     * registered elsewhere and referenced. Use it for a group of actions that belongs to one call
     * site: it can carry its own compensation and listeners, and it unwinds as a unit.
     *
     * <p>The nested operation is registered into the scope that owns this position - the
     * enclosing container's, or the choice's when this is one of its branches - so it is
     * visible from anywhere inside that scope's subtree and from nowhere outside it, and its id
     * must be unique across the state machine. Its own members resolve against its own scope
     * first and the enclosing chain after, so it can reach what encloses it while nothing can
     * reach into it.
     *
     * <p>The members declared inside it receive the same context this position does. A group that
     * needs a context of its own is registered on the state machine and referenced with
     * {@link #run(String, ContextMapper)} or {@link #run(String, BiFunction, BiConsumer)}.
     *
     * @param id the operation's id; must be unique across the state machine
     * @param configurer callback that declares the members
     *
     * @return this def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is blank or {@code configurer} is
     *         {@code null}
     */
    SELF operation(String id, Consumer<OperationDef<T, C>> configurer);

}
