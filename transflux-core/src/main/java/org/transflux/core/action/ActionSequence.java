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
 * <p><b>Member context.</b> A context is declared where the action is declared. Every inline
 * declaration comes in three shapes: the plain one inherits the enclosing context {@code C}; one
 * taking a {@code Class<N>} declares its own and runs pass-through, which requires {@code N} to
 * accept {@code C}; and one taking a {@code Class<N>} and a mapper - a {@link ContextMapper}, or
 * the id of a registered {@link MapperDef} - declares its own and crosses the boundary. A by-id reference reads its callee's context from the registry rather
 * than restating it, so its mapper-bearing forms take the mapper alone - a registered
 * {@link MapperDef} by id, or an inline {@link ContextMapper}, which a lambda satisfies for the
 * read-only projection case. The build pipeline validates that pass-through crossings are
 * assignment-compatible and that a registered mapper's parent and child types line up with the
 * call site.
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
     * Appends a reference to the action registered under {@code id}, mapping the context at the
     * call boundary with an inline {@link ContextMapper}.
     * <p>
     * A lambda is the read-only projection form: {@code ContextMapper} has one abstract method, so
     * {@code run("id", parent -> child)} supplies {@code mapTo} and leaves
     * {@link ContextMapper#mapFrom(Object, Object) mapFrom} the interface's no-op. There is
     * deliberately no separate {@code Function} overload - it would carry the same descriptor and
     * make every lambda written here ambiguous.
     *
     * @param id the registered action id
     * @param inlineMapper the mapper to apply at the boundary
     *
     * @return this def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is blank or {@code inlineMapper} is
     *         {@code null}
     */
    SELF run(String id, ContextMapper<C, ?> inlineMapper);

    /**
     * Declares an imperative action inline at this position, from a supplied {@link Step}
     * instance. The action is registered into the scope that owns this position - the enclosing
     * container's, or the choice's when this is one of its branches - so it is visible from
     * anywhere inside that scope's subtree, including a sibling branch, and from nowhere outside
     * it. Its id must be unique across the state machine.
     *
     * @param id the action id; must be unique across the state machine
     * @param step the step to invoke
     *
     * @return this def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is blank or {@code step} is
     *         {@code null}
     */
    SELF step(String id, Step<? super T, C> step);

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
     * <p>This form is typed against the enclosing context and runs pass-through: the members
     * declared inside it receive the same context this position does. To give it a context of its
     * own, use {@link #operation(String, Class, Consumer)} or, to cross a boundary the enclosing
     * context cannot widen to, {@link #operation(String, Class, ContextMapper, Consumer)}.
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

    /**
     * Declares an imperative action inline against a context of its own, running pass-through.
     * <p>
     * Nothing maps at this boundary, so {@code contextType} must accept the enclosing context - it
     * may widen (an action written against a supertype, or against {@link Object} because it
     * ignores the context) but it may not narrow. To narrow, supply a mapper.
     *
     * @param id the action id; must be unique across the state machine
     * @param contextType the context the action runs against
     * @param step the step to invoke
     * @param <N> the declared context type
     *
     * @return this def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is blank or either other argument is
     *         {@code null}
     */
    <N> SELF step(String id, Class<N> contextType, Step<? super T, N> step);

    /**
     * Declares an imperative action inline against a context of its own, produced by
     * {@code mapper} from the enclosing one. See {@link #step(String, Class, Step)} for the
     * pass-through form.
     * <p>
     * The mapper's {@link ContextMapper#mapFrom(Object, Object) mapFrom} writes back once the
     * action completes, exactly as it does at a mapped by-id call site.
     *
     * @param id the action id; must be unique across the state machine
     * @param contextType the context the action runs against
     * @param mapper produces the action's context from the enclosing one
     * @param step the step to invoke
     * @param <N> the declared context type
     *
     * @return this def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is blank or any other argument is
     *         {@code null}
     */
    <N> SELF step(String id, Class<N> contextType, ContextMapper<C, N> mapper, Step<? super T, N> step);

    /**
     * Configurer form of {@link #step(String, Class, Step)}, for a member that also wants
     * listeners or a compensation. The configurer must call {@code using(...)} to supply the
     * body.
     *
     * @param id the action id; must be unique across the state machine
     * @param contextType the context the action runs against
     * @param configurer callback that configures the member
     * @param <N> the declared context type
     *
     * @return this def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is blank or either other argument is
     *         {@code null}
     */
    <N> SELF step(String id, Class<N> contextType, Consumer<StepDef<T, N>> configurer);

    /**
     * Configurer form of {@link #step(String, Class, ContextMapper, Step)}.
     *
     * @param id the action id; must be unique across the state machine
     * @param contextType the context the action runs against
     * @param mapper produces the action's context from the enclosing one
     * @param configurer callback that configures the member
     * @param <N> the declared context type
     *
     * @return this def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is blank or any other argument is
     *         {@code null}
     */
    <N> SELF step(String id, Class<N> contextType, ContextMapper<C, N> mapper,
                  Consumer<StepDef<T, N>> configurer);

    /**
     * {@link #step(String, Class, ContextMapper, Step)} with the mapper registered on the state
     * machine and named by id. The build checks that its parent type accepts the enclosing
     * context and its child type is assignable to {@code contextType}.
     *
     * @param id the action id; must be unique across the state machine
     * @param contextType the context the action runs against
     * @param mapperId the registered mapper that produces the action's context
     * @param step the step to invoke
     * @param <N> the declared context type
     *
     * @return this def for chaining
     *
     * @throws TransfluxValidationException if either id is blank or any other argument is
     *         {@code null}
     */
    <N> SELF step(String id, Class<N> contextType, String mapperId, Step<? super T, N> step);

    /**
     * Configurer form of {@link #step(String, Class, String, Step)}.
     *
     * @param id the action id; must be unique across the state machine
     * @param contextType the context the action runs against
     * @param mapperId the registered mapper that produces the action's context
     * @param configurer callback that configures the member
     * @param <N> the declared context type
     *
     * @return this def for chaining
     *
     * @throws TransfluxValidationException if either id is blank or any other argument is
     *         {@code null}
     */
    <N> SELF step(String id, Class<N> contextType, String mapperId, Consumer<StepDef<T, N>> configurer);

    /**
     * Declares a multi-branch choice against a context of its own, running pass-through. Its
     * branches, and everything they declare, run against {@code contextType}.
     *
     * @param id the choice's id; must be unique across the state machine
     * @param contextType the context the choice runs against
     * @param configurer callback that declares the branches
     * @param <N> the declared context type
     *
     * @return this def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is blank or either other argument is
     *         {@code null}
     */
    <N> SELF choice(String id, Class<N> contextType,
                    Consumer<ChoiceDef<T, N>> configurer);

    /**
     * Declares a multi-branch choice against a context of its own, produced by {@code mapper}
     * from the enclosing one.
     *
     * @param id the choice's id; must be unique across the state machine
     * @param contextType the context the choice runs against
     * @param mapper produces the choice's context from the enclosing one
     * @param configurer callback that declares the branches
     * @param <N> the declared context type
     *
     * @return this def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is blank or any other argument is
     *         {@code null}
     */
    <N> SELF choice(String id, Class<N> contextType, ContextMapper<C, N> mapper, Consumer<ChoiceDef<T, N>> configurer);

    /**
     * {@link #choice(String, Class, ContextMapper, Consumer)} with the mapper registered on the
     * state machine and named by id; see {@link #step(String, Class, String, Step)}.
     *
     * @param id the choice's id; must be unique across the state machine
     * @param contextType the context the choice runs against
     * @param mapperId the registered mapper that produces the choice's context
     * @param configurer callback that declares the branches
     * @param <N> the declared context type
     *
     * @return this def for chaining
     *
     * @throws TransfluxValidationException if either id is blank or any other argument is
     *         {@code null}
     */
    <N> SELF choice(String id, Class<N> contextType, String mapperId, Consumer<ChoiceDef<T, N>> configurer);

    /**
     * Declares a nested sequence against a context of its own, running pass-through. Its members,
     * and everything they declare, run against {@code contextType}.
     *
     * @param id the operation's id; must be unique across the state machine
     * @param contextType the context the operation runs against
     * @param configurer callback that declares the members
     * @param <N> the declared context type
     *
     * @return this def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is blank or either other argument is
     *         {@code null}
     */
    <N> SELF operation(String id, Class<N> contextType, Consumer<OperationDef<T, N>> configurer);

    /**
     * Declares a nested sequence against a context of its own, produced by {@code mapper} from the
     * enclosing one. This is how an inline declaration reaches a context the enclosing one cannot
     * simply widen to.
     *
     * @param id the operation's id; must be unique across the state machine
     * @param contextType the context the operation runs against
     * @param mapper produces the operation's context from the enclosing one
     * @param configurer callback that declares the members
     * @param <N> the declared context type
     *
     * @return this def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is blank or any other argument is
     *         {@code null}
     */
    <N> SELF operation(String id, Class<N> contextType, ContextMapper<C, N> mapper,
                       Consumer<OperationDef<T, N>> configurer);

    /**
     * {@link #operation(String, Class, ContextMapper, Consumer)} with the mapper registered on the
     * state machine and named by id; see {@link #step(String, Class, String, Step)}.
     *
     * @param id the operation's id; must be unique across the state machine
     * @param contextType the context the operation runs against
     * @param mapperId the registered mapper that produces the operation's context
     * @param configurer callback that declares the members
     * @param <N> the declared context type
     *
     * @return this def for chaining
     *
     * @throws TransfluxValidationException if either id is blank or any other argument is
     *         {@code null}
     */
    <N> SELF operation(String id, Class<N> contextType, String mapperId, Consumer<OperationDef<T, N>> configurer);

}
