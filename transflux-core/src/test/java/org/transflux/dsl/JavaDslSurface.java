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

package org.transflux.dsl;

import org.slf4j.event.Level;
import org.transflux.core.ComponentFactory;
import org.transflux.core.StateMachine;
import org.transflux.core.StateMachineDef;
import org.transflux.core.Transflux;
import org.transflux.core.action.ActionExecution;
import org.transflux.core.action.ActionListener;
import org.transflux.core.action.Compensation;
import org.transflux.core.action.ContextMapper;
import org.transflux.core.action.ForkableContext;
import org.transflux.core.action.NoMatchBehavior;
import org.transflux.core.action.Step;
import org.transflux.core.condition.Condition;
import org.transflux.core.exception.TransfluxConditionException;
import org.transflux.core.exception.TransfluxContextException;
import org.transflux.core.exception.TransfluxNoMatchException;
import org.transflux.core.logging.ExecutionLogging;
import org.transflux.core.state.StateApplier;
import org.transflux.core.state.StateChange;
import org.transflux.core.state.StateListener;
import org.transflux.core.state.StateResolver;
import org.transflux.core.transition.Transition;
import org.transflux.core.transition.ProcessResult;
import org.transflux.core.transition.TransitionExecution;
import org.transflux.core.transition.TransitionListener;
import org.transflux.core.transition.TransitionResult;
import org.transflux.core.trigger.Trigger;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import static org.transflux.core.condition.Expression.spel;

/**
 * Every DSL call shape a host would write, written the way a host writes it: in Java, from outside
 * {@code org.transflux.core.impl}, with implicitly-typed lambdas.
 * <p>
 * This class exists to be <em>compiled</em>. The specs that drive it check that the shapes behave,
 * but the assertion that matters most is made by javac before any test runs: an overload family
 * that a lambda cannot pick between, a generic signature that will not infer from a call site, or
 * a type a host cannot reach fails the build here rather than in a host's IDE.
 *
 * <p>Groovy cannot make that assertion. It resolves overloads at runtime against the argument's
 * actual class and coerces closures to whatever functional interface the chosen method wants, so a
 * call that javac rejects as ambiguous dispatches happily from a spec. The DSL is Java's public
 * surface, so it needs a Java caller.
 *
 * <p>When adding an overload to the DSL - especially one whose parameter is a functional interface
 * - add its call shape here.
 */
public final class JavaDslSurface {

    private JavaDslSurface() {
        // fixture holder — no instances
    }

    /**
     * The entity every fixture below transitions. The trail is concurrent because async actions
     * write to it from the pool while the caller may still be writing from its own thread.
     */
    public static final class Order implements Trackable {
        public String state = "s1";
        public final List<String> trail = new CopyOnWriteArrayList<>();

        public String label() {
            return "o-1";
        }

        @Override
        public List<String> trail() {
            return trail;
        }

        @Override
        public String currentState() {
            return state;
        }

        @Override
        public void currentState(String next) {
            state = next;
        }
    }

    private static final StateResolver<Trackable> TRACKED_RESOLVER = Trackable::currentState;
    private static final StateApplier<Trackable> TRACKED_APPLIER = Trackable::currentState;
    private static final TrackStep TRACK_STEP = new TrackStep();
    private static final IsTracked IS_TRACKED = new IsTracked();

    /**
     * A trait two unrelated entities share. A component written against it registers on a machine
     * for either, which is what the contravariant entity type buys.
     */
    public interface Trackable {
        List<String> trail();

        String currentState();

        void currentState(String next);
    }

    /** The second entity, so a component shared across entity types has two machines to sit on. */
    public static final class Shipment implements Trackable {
        private String state = "s1";
        private final List<String> trail = new CopyOnWriteArrayList<>();

        @Override
        public List<String> trail() {
            return trail;
        }

        @Override
        public String currentState() {
            return state;
        }

        @Override
        public void currentState(String next) {
            state = next;
        }
    }

    /** A supertype of the transition's context, so a pass-through declaration has room to widen. */
    public interface HasOrderId {
        String orderId();
    }

    /** A context that can copy itself, so async work has something to fork. */
    public static final class OrderCtx implements ForkableContext<OrderCtx>, HasOrderId {
        public String orderId = "o-1";
        public String customerId = "c-1";
        public String receipt;

        @Override
        public String orderId() {
            return orderId;
        }

        @Override
        public OrderCtx fork() {
            OrderCtx copy = new OrderCtx();
            copy.orderId = orderId;
            copy.customerId = customerId;
            return copy;
        }
    }

    /** What a mapper produces at a boundary. */
    public static final class NotifyCtx {
        public final String orderId;
        public String receipt;

        public NotifyCtx(String orderId) {
            this.orderId = orderId;
        }
    }

    /** A compensation written against an interface the context implements. */
    public static final class WideUndo implements Compensation<Order, HasOrderId> {
        @Override
        public void compensate(Order order, HasOrderId ctx, Throwable failure) {
            order.trail.add("wide-undo:" + ctx.orderId());
        }
    }

    /** A step written against an interface the context implements, so it is declared as it is. */
    public static final class IgnoresContext implements Step<Order, HasOrderId> {
        @Override
        public void execute(Order order, HasOrderId ctx, Transition t) {
            order.trail.add("widened:" + ctx.orderId());
        }
    }

    /** A condition written against an interface the context implements, so it is passed as it is. */
    public static final class HasOrderIdCondition implements Condition<Order, HasOrderId> {
        @Override
        public boolean test(Order order, HasOrderId ctx, Transition t) {
            order.trail.add("condition:" + ctx.orderId());
            return true;
        }
    }

    /** A transition listener written against an interface the context implements. */
    public static final class HasOrderIdAudit implements TransitionListener<Order, HasOrderId> {
        @Override
        public void onTransition(Order order, HasOrderId ctx, TransitionExecution<Order> execution) {
            order.trail.add("transition:" + execution.phase() + ":" + ctx.orderId());
        }
    }

    /**
     * A mapper with a real {@code mapFrom}, so the write-back at a mapped boundary is observable.
     * <p>
     * It writes back only what the child produced. Every mapped member gets its own {@code mapFrom}
     * call, so an unconditional write would have each boundary clobber the one before it.
     */
    public static final class NotifyFromOrder implements ContextMapper<Order, OrderCtx, NotifyCtx> {
        @Override
        public NotifyCtx mapTo(Order order, OrderCtx parent) {
            return new NotifyCtx(parent.orderId);
        }

        @Override
        public void mapFrom(OrderCtx parent, NotifyCtx child) {
            if (child.receipt != null) {
                parent.receipt = child.receipt;
            }
        }
    }

    /** A mapping written against supertypes of the entity and the context, so it is passed as it is. */
    public static final class NotifyFromAnyOrder implements ContextMapper<Object, HasOrderId, NotifyCtx> {
        @Override
        public NotifyCtx mapTo(Object entity, HasOrderId parent) {
            return new NotifyCtx(parent.orderId());
        }
    }

    /** A trigger's mapping as a class: it builds the context from the entity and the event payload. */
    public static final class OrderCtxFromEvent implements ContextMapper<Order, Object, OrderCtx> {
        @Override
        public OrderCtx mapTo(Order order, Object event) {
            OrderCtx ctx = new OrderCtx();
            ctx.receipt = String.valueOf(event);
            return ctx;
        }
    }

    /** A mapping as a method, for the method-reference shape. */
    public static NotifyCtx notifyFor(Order order, OrderCtx parent) {
        return new NotifyCtx(parent.orderId);
    }

    public static final class RecordingStep implements Step<Order, OrderCtx> {
        @Override
        public void execute(Order order, OrderCtx ctx, Transition t) {
            order.trail.add("recording");
        }
    }

    /** Leaves a receipt on its context, so a write-back has something to carry. */
    public static final class NotifyStep implements Step<Order, NotifyCtx> {
        @Override
        public void execute(Order order, NotifyCtx ctx, Transition t) {
            order.trail.add("notify:" + ctx.orderId);
            ctx.receipt = "r-" + ctx.orderId;
        }
    }

    public static final class RollbackCompensation implements Compensation<Order, OrderCtx> {
        @Override
        public void compensate(Order order, OrderCtx ctx, Throwable failure) {
            order.trail.add("-rolled-back");
        }
    }

    /**
     * Every mapper-bearing call shape on a container member.
     * <p>
     * The lambda forms are the ones that broke: {@code ContextMapper} and any other single-method
     * interface of the same shape are indistinguishable to javac at an implicitly-typed lambda, so
     * only one of them may live under a given name.
     *
     * @return the built state machine
     */
    public static StateMachine<Order> mapperCallSites() {
        return Transflux.defineStateMachine(Order.class)
            .withStateResolver(o -> o.state)
            .withStateApplier((o, s) -> o.state = s)
            .step("record", OrderCtx.class, new RecordingStep())
            .step("notify", NotifyCtx.class, new NotifyStep())
            .state("s1")
            .transition("t", "s1", "s2", OrderCtx.class, t -> t
                .operation("op", c -> c
                    // pass-through: same context type on both sides
                    .run("record")
                    // mapped: every shape that can carry a mapping
                    .run("notify", (order, parent) -> new NotifyCtx(parent.orderId))
                    .run("notify", new NotifyFromAnyOrder())
                    .run("notify", JavaDslSurface::notifyFor)
                    .run("notify", (order, parent) -> new NotifyCtx(parent.orderId),
                         (parent, notify) -> parent.receipt = notify.receipt)))
            .state("s2")
            .build();
    }

    /**
     * The whole member grammar at a branch and at a default-branch position - the same family
     * {@link #mapperCallSites()} exercises on a container, proving the three positions really do
     * take the same call shapes and not merely the same method names.
     *
     * @return the built state machine
     */
    public static StateMachine<Order> branchMemberShapes() {
        return Transflux.defineStateMachine(Order.class)
            .withStateResolver(o -> o.state)
            .withStateApplier((o, s) -> o.state = s)
            .step("record", OrderCtx.class, new RecordingStep())
            .step("notify", NotifyCtx.class, new NotifyStep())
            .state("s1")
            .transition("t", "s1", "s2", OrderCtx.class, t -> t
                .operation("op", c -> c
                    .choice("branching", choice -> choice
                        .branch("taken", b -> b
                            .condition("always", (order, ctx) -> true)
                            .run("record")
                            .run("notify", (order, parent) -> new NotifyCtx(parent.orderId))
                            .run("notify", (order, parent) -> new NotifyCtx(parent.orderId),
                                 (parent, notify) -> parent.receipt = notify.receipt)
                            .step("branch-instance", (order, ctx, view) -> order.trail.add("branch-inline"))
                            .step("branch-configured", step -> step
                                .using(new RecordingStep()))
                            .operation("branch-group", g -> g
                                .step("branch-member", new RecordingStep()))
                            .choice("nested-in-branch", inner -> inner
                                .branch("deep", branch -> branch
                                    .condition("deep-condition", (order, ctx) -> true)
                                    .run("record"))))
                        .defaultBranch(d -> d
                            .run("record")
                            .run("notify", (order, parent) -> new NotifyCtx(parent.orderId))
                            .run("notify", (order, parent) -> new NotifyCtx(parent.orderId),
                                 (parent, notify) -> parent.receipt = notify.receipt)
                            .step("default-instance", (order, ctx, view) -> order.trail.add("default-inline"))
                            .step("default-configured", step -> step
                                .using(new RecordingStep()))
                            .operation("default-group", g -> g
                                .step("default-member", new RecordingStep()))
                            .choice("nested-in-default", inner -> inner
                                .branch("deep-default", branch -> branch
                                    .condition("deep-default-condition", (order, ctx) -> true)
                                    .run("record")))))))
            .state("s2")
            .build();
    }

    /**
     * Every condition registration form under one {@code condition} name, at a context-typed
     * registration, beside the untyped condition and step registrations written as lambdas. The
     * four bodies are separated by what they take - three parameters for a
     * {@link org.transflux.core.condition.Condition}, two for a {@code BiPredicate}, one for a
     * {@code Predicate}, and an {@code Expression} rather than a lambda - which is what lets an
     * implicitly-typed lambda pick one of them.
     *
     * @return the built state machine
     */
    public static StateMachine<Order> typedConditions() {
        return Transflux.defineStateMachine(Order.class)
            .withStateResolver(o -> o.state)
            .withStateApplier((o, s) -> o.state = s)
            .condition("as-condition", OrderCtx.class, (order, ctx, view) -> true)
            .condition("as-bipredicate", OrderCtx.class, (order, ctx) -> true)
            .condition("as-predicate", OrderCtx.class, order -> true)
            .condition("as-expression", OrderCtx.class, spel("true"))
            .condition("untyped-condition", (order, ctx, view) -> ctx != null)
            .condition("untyped-bipredicate", (order, ctx) -> ctx != null)
            .step("untyped-step", (order, ctx, view) -> order.trail.add("untyped"))
            .state("s1")
            .transition("t", "s1", "s2", OrderCtx.class, t -> t
                .preCondition("as-condition")
                .preCondition("as-bipredicate")
                .preCondition("as-predicate")
                .preCondition("as-expression")
                .preCondition("untyped-condition")
                .preCondition("untyped-bipredicate")
                .step("record", new RecordingStep())
                .run("untyped-step"))
            .state("s2")
            .build();
    }

    /**
     * Choices registered at state-machine level against a context, one falling through to its
     * default branch, and reached by id - which says nothing about the form they were authored in;
     * beside them an untyped operation and choice, registered against {@code Object}.
     *
     * @return the built state machine
     */
    public static StateMachine<Order> registeredChoice() {
        return Transflux.defineStateMachine(Order.class)
            .withStateResolver(o -> o.state)
            .withStateApplier((o, s) -> o.state = s)
            .step("record", OrderCtx.class, new RecordingStep())
            .choice("flat", OrderCtx.class, choice -> choice
                .branch("always", b -> b
                    .condition("yes", (order, ctx) -> true)
                    .run("record"))
                .branch("named-expression", b -> b
                    .condition("never", spel("false"))
                    .run("record")))
            .choice("defaulted", OrderCtx.class, choice -> choice
                .branch("never", b -> b
                    .condition("no", (order, ctx) -> false)
                    .step("unreached", (order, ctx, view) -> order.trail.add("unreached")))
                .defaultBranch(d -> d
                    .step("fallback", (order, ctx, view) -> order.trail.add("fallback"))))
            .operation("untyped-op", op -> op
                .step("untyped-op-member", (order, ctx, view) -> order.trail.add("untyped-op")))
            .choice("untyped-choice", choice -> choice
                .branch("untyped-always", b -> b
                    .condition("untyped-yes", order -> true)
                    .step("untyped-choice-member", (order, ctx, view) -> order.trail.add("untyped-choice"))))
            .state("s1")
            .transition("t", "s1", "s2", OrderCtx.class, t -> t
                .operation("op", c -> c
                    .run("flat")
                    .run("defaulted")
                    .run("untyped-op")
                    .run("untyped-choice")))
            .state("s2")
            .build();
    }

    /**
     * A choice attached straight to a transition's action slot - the slot holds one action,
     * and a choice is one, so it needs no wrapping operation.
     *
     * @return the built state machine
     */
    public static StateMachine<Order> transitionChoice() {
        return Transflux.defineStateMachine(Order.class)
            .withStateResolver(o -> o.state)
            .withStateApplier((o, s) -> o.state = s)
            .step("record", OrderCtx.class, new RecordingStep())
            .state("s1")
            .transition("t", "s1", "s2", OrderCtx.class, t -> t
                .choice("route", choice -> choice
                    .branch("premium", b -> b
                        .condition("is-premium", (order, ctx) -> "o-1".equals(ctx.orderId))
                        .step("shared", (order, ctx, view) -> order.trail.add("shared"))
                        .run("record"))
                    .branch("standard", b -> b
                        .condition("is-standard", (order, ctx) -> false)
                        .step("standard-step", (order, ctx, view) -> order.trail.add("standard")))
                    .defaultBranch(d -> d.run("record"))))
            .state("s2")
            .build();
    }

    /**
     * A sequence declared in place, at each position that holds one: inside a container, inside a
     * branch and a default branch, and nested two deep. The nesting is what proves the form is
     * recursive rather than a single extra level.
     *
     * @return the built state machine
     */
    public static StateMachine<Order> inlineSequenceShapes() {
        return Transflux.defineStateMachine(Order.class)
            .withStateResolver(o -> o.state)
            .withStateApplier((o, s) -> o.state = s)
            .step("record", OrderCtx.class, new RecordingStep())
            .state("s1")
            .transition("t", "s1", "s2", OrderCtx.class, t -> t
                .operation("op", c -> c
                    .operation("in-container", inner -> inner
                        .step("in-container-step", (order, ctx, view) -> order.trail.add("in-container"))
                        .run("record"))
                    .operation("nested", inner -> inner
                        .step("nested-step", (order, ctx, view) -> order.trail.add("nested"))
                        .operation("two-deep", deepest -> deepest
                            .step("two-deep-step", (order, ctx, view) -> order.trail.add("two-deep"))))
                    .choice("branching", choice -> choice
                        .branch("taken", b -> b
                            .condition("always", (order, ctx) -> true)
                            .operation("in-branch", inner -> inner
                                .step("in-branch-step", (order, ctx, view) -> order.trail.add("in-branch"))
                                .choice("deep-choice", deep -> deep
                                    .branch("deep-taken", branch -> branch
                                        .condition("deep-always", (order, ctx) -> true)
                                        .run("record")))))
                        .defaultBranch(d -> d
                            .operation("in-default", inner -> inner
                                .step("in-default-step", (order, ctx, view) -> order.trail.add("in-default")))))))
            .state("s2")
            .build();
    }

    /**
     * A step written against a supertype of the enclosing context, declared as it is: the instance
     * form and {@code using(...)} at each position that holds a sequence, and the typed
     * registrations.
     *
     * @return the built state machine
     */
    public static StateMachine<Order> widerContextShapes() {
        Step<Object, Object> ignoresAll = (entity, ctx, view) -> ((Order) entity).trail.add("object");
        return Transflux.defineStateMachine(Order.class)
            .withStateResolver(o -> o.state)
            .withStateApplier((o, s) -> o.state = s)
            .step("registered", OrderCtx.class, new IgnoresContext())
            .step("registered-configured", OrderCtx.class, st -> st.using(new IgnoresContext()))
            .state("s1")
            .transition("t", "s1", "s2", OrderCtx.class, t -> t
                .step("body", new IgnoresContext())
                .step("body-object", ignoresAll)
                .step("body-configured", st -> st
                    .using(new IgnoresContext())
                    .withCompensation(new WideUndo())
                    .forException(IllegalStateException.class, new WideUndo()))
                .step("body-inferred", (order, ctx, view) -> order.trail.add("inferred:" + ctx.customerId))
                .run("registered")
                .run("registered-configured")
                .operation("op", op -> op
                    .withCompensation(new WideUndo())
                    .step("in-op", new IgnoresContext()))
                .choice("route", choice -> choice
                    .branch("taken", b -> b
                        .condition("always", (order, ctx) -> true)
                        .step("in-branch", new IgnoresContext())))
                .choice("fallback", choice -> choice
                    .branch("skipped", b -> b
                        .condition("never", (order, ctx) -> false)
                        .step("in-skipped", new IgnoresContext()))
                    .defaultBranch(d -> d.step("in-default", new IgnoresContext()))))
            .state("s2")
            .build();
    }

    /**
     * Conditions, predicates and listeners written against a supertype of the context, passed as
     * they are: at every condition position, every listener hook and {@code using(...)}, and the
     * typed registrations.
     *
     * @return the built state machine
     */
    public static StateMachine<Order> widerConditionAndListenerShapes() {
        BiPredicate<Object, HasOrderId> hasId = (entity, ctx) -> ctx.orderId() != null;
        Condition<Object, HasOrderId> firstPass = (entity, ctx, view) -> !((Order) entity).trail.contains("looped");
        ActionListener<Object, Object> anyAction = (entity, ctx, execution) ->
            ((Order) entity).trail.add("action:" + execution.actionId());
        return Transflux.defineStateMachine(Order.class)
            .withStateResolver(o -> o.state)
            .withStateApplier((o, s) -> o.state = s)
            .condition("registered", OrderCtx.class, new HasOrderIdCondition())
            .condition("registered-predicate", OrderCtx.class, hasId)
            .transitionListener("audit", OrderCtx.class, new HasOrderIdAudit())
            .actionListener("actions", OrderCtx.class, anyAction)
            .manualTrigger("go", OrderCtx.class, m -> m
                .preCondition("trigger-condition", new HasOrderIdCondition())
                .preCondition("trigger-predicate", hasId))
            .state("s1")
            .transition("t", "s1", "s2", OrderCtx.class, t -> t
                .trigger("go")
                .manualTrigger("here", m -> m
                    .preCondition("in-place-condition", new HasOrderIdCondition())
                    .preCondition("in-place-predicate", hasId))
                .preCondition("pre", new HasOrderIdCondition())
                .preCondition("pre-predicate", hasId)
                .preCondition("registered")
                .preCondition("registered-predicate")
                .postCondition("post", new HasOrderIdCondition())
                .postCondition("post-predicate", hasId)
                .onStart("start", new HasOrderIdAudit())
                .onComplete("complete", l -> l.using(new HasOrderIdAudit()))
                .onComplete("audit")
                .onError("error", new HasOrderIdAudit())
                .step("loop", st -> st
                    .using((order, ctx, view) -> order.trail.add("looped"))
                    .repeatWhile("first-pass", firstPass)
                    .onStart("each", anyAction)
                    .onComplete("each-configured", l -> l.using(anyAction))
                    .onComplete("actions")
                    .onError("each-error", anyAction))
                .step("never", st -> st
                    .using((order, ctx, view) -> order.trail.add("never"))
                    .repeatWhile("has-no-id", hasId.negate()))
                .choice("route", c -> c
                    .branch("by-condition", b -> b
                        .condition("branch", new HasOrderIdCondition())
                        .step("taken", (order, ctx, view) -> order.trail.add("taken")))
                    .branch("by-predicate", b -> b
                        .condition("branch-predicate", hasId)
                        .step("skipped", (order, ctx, view) -> order.trail.add("skipped")))))
            .state("s2")
            .build();
    }

    /**
     * The declaration shapes: inline steps in each form, a choice with branches, and the
     * configurer forms that carry listeners and compensation.
     *
     * @return the built state machine
     */
    public static StateMachine<Order> declarationShapes() {
        return Transflux.defineStateMachine(Order.class)
            .withStateResolver(o -> o.state)
            .withStateApplier((o, s) -> o.state = s)
            .state("s1")
            .transition("t", "s1", "s2", OrderCtx.class, t -> t
                .operation("op", c -> c
                    .step("inline-instance", (order, ctx, view) -> order.trail.add("inline"))
                    .step("inline-configured", step -> step
                        .using(new RecordingStep())
                        .withCompensation(new RollbackCompensation())
                        .onStart("watch-start", (order, ctx, execution) -> { })
                        .onComplete("watch-done", (order, ctx, execution) -> { })
                        .onError("watch-fail", (order, ctx, execution) -> { }))
                    .choice("branching", choice -> choice
                        .branch("premium", b -> b
                            .condition("is-premium", (order, ctx) -> "o-1".equals(ctx.orderId))
                            .step("premium-step", (order, ctx, view) -> order.trail.add("premium")))
                        .defaultBranch(d -> d.step("default-step", (order, ctx, view) -> order.trail.add("default"))))))
            .state("s2")
            .build();
    }

    /**
     * Compensation declaration in all three channels, including the {@code forException}
     * continuation, whose fluent chain has to hand the def back for the next call to compile.
     *
     * @return the built state machine
     */
    public static StateMachine<Order> compensationShapes() {
        return Transflux.defineStateMachine(Order.class)
            .withStateResolver(o -> o.state)
            .withStateApplier((o, s) -> o.state = s)
            .state("s1")
            .transition("t", "s1", "s2", OrderCtx.class, t -> t
                .operation("op", c -> c
                    .withCompensation((order, ctx, failure) -> order.trail.add("-container"))
                    .step("charge", step -> step
                        .using(new RecordingStep())
                        .withCompensation(new RollbackCompensation())
                        .forException(IllegalStateException.class, (order, ctx, failure) -> order.trail.add("-illegal"))
                        .forException(RuntimeException.class, new RollbackCompensation()))))
            .state("s2")
            .build();
    }

    /**
     * Every loop condition form, on each action form and on a registration, with the trail as the
     * cursor each condition reads: each loop runs until the trail reaches its own length.
     *
     * @return the built state machine
     */
    public static StateMachine<Order> loopShapes() {
        return Transflux.defineStateMachine(Order.class)
            .withStateResolver(o -> o.state)
            .withStateApplier((o, s) -> o.state = s)
            .condition("below-seven", order -> order.trail.size() < 7)
            .step("registered-loop", OrderCtx.class, st -> st
                .using((order, ctx, view) -> order.trail.add("registered"))
                .repeatWhile("registered-while", (order, ctx) -> order.trail.size() < 8))
            .state("s1")
            .transition("t", "s1", "s2", OrderCtx.class, t -> t
                .step("mono", st -> st
                    .using((order, ctx, view) -> order.trail.add("mono"))
                    .repeatWhile("mono-while", order -> order.trail.size() < 2)
                    .withMaxIterations(5))
                .operation("bi", op -> op
                    .repeatWhile("bi-while", (order, ctx) -> order.trail.size() < 3)
                    .step("bi-step", (order, ctx, view) -> order.trail.add("bi")))
                .choice("cond", choice -> choice
                    .repeatWhile("cond-while", (order, ctx, view) -> order.trail.size() < 4)
                    .branch("always", b -> b
                        .condition("always", (order, ctx) -> true)
                        .step("cond-step", (order, ctx, view) -> order.trail.add("cond"))))
                .step("expr", st -> st
                    .using((order, ctx, view) -> order.trail.add("expr"))
                    .repeatWhile("expr-while", spel("trail.size() < 5")))
                .step("derived", st -> st
                    .using((order, ctx, view) -> order.trail.add("derived"))
                    .repeatWhile(spel("trail.size() < 6")))
                .step("ref", st -> st
                    .using((order, ctx, view) -> order.trail.add("ref"))
                    .repeatWhile("below-seven"))
                .run("registered-loop"))
            .state("s2")
            .build();
    }

    /**
     * The execution logging registration, with the entity label written as a method reference, and
     * a per-owner listener with a typed-lambda label on a transition that declares its context.
     *
     * @return the built state machine
     */
    public static StateMachine<Order> executionLoggingShapes() {
        return Transflux.defineStateMachine(Order.class)
            .withStateResolver(o -> o.state)
            .withStateApplier((o, s) -> o.state = s)
            .withExecutionLogging(ExecutionLogging.atLevel(Level.INFO)
                                      .withEntityLabel(Order::label)
                                      .withTimings())
            .step("record", OrderCtx.class, new RecordingStep())
            .state("s1", s -> s
                .onExit("log-exit", ExecutionLogging.defaults().stateListener()))
            .transition("t", "s1", "s2", OrderCtx.class, t -> t
                .onComplete("log-payment", ExecutionLogging.atLevel(Level.DEBUG)
                    .withEntityLabel((Order o) -> o.label())
                    .withContext()
                    .transitionListener())
                .run("record"))
            .state("s2")
            .build();
    }

    /**
     * The async listener declaration on each of the three listener categories.
     *
     * @return the built state machine, which owns a pool and must be closed
     */
    public static StateMachine<Order> asyncListenerShapes() {
        return Transflux.defineStateMachine(Order.class)
            .withStateResolver(o -> o.state)
            .withStateApplier((o, s) -> o.state = s)
            .onAnyStateEntry("state-async", l -> l
                .using((order, ctx, change) -> order.trail.add("state-async"))
                .withAsync())
            .onAnyTransitionComplete("transition-async", l -> l
                .using((order, ctx, execution) -> order.trail.add("transition-async"))
                .withAsync())
            .step("record", OrderCtx.class, step -> step
                .using(new RecordingStep())
                .onComplete("action-async", l -> l
                    .using((order, ctx, execution) -> order.trail.add("action-async"))
                    .withAsync()))
            .state("s1")
            .transition("t", "s1", "s2", OrderCtx.class, t -> t
                .run("record"))
            .state("s2", s -> s
                .onExit("state-exit-async", l -> l
                    .using((order, ctx, change) -> order.trail.add("state-exit-async"))
                    .withAsync()))
            .build();
    }

    /**
     * Executor configuration through a thread factory.
     *
     * @return the built state machine, which owns a pool and must be closed
     */
    public static StateMachine<Order> executorConfiguration() {
        return Transflux.defineStateMachine(Order.class)
            .withStateResolver(o -> o.state)
            .withStateApplier((o, s) -> o.state = s)
            .withAsyncPool(2, 8, runnable -> {
                Thread thread = new Thread(runnable, "host-named-async");
                thread.setDaemon(true);
                return thread;
            })
            .step("record", OrderCtx.class, new RecordingStep())
            .state("s1")
            .transition("t", "s1", "s2", OrderCtx.class, t -> t
                .asyncActions(tail -> tail
                    .step("thread", (order, ctx, view) -> order.trail.add(Thread.currentThread().getName()))
                    .run("record")))
            .state("s2")
            .build();
    }

    /**
     * The member grammar at a transition position. A transition's body is a sequence like any
     * other, so every form has to resolve here too - several members in a row, a call-site mapper,
     * and the context-declaring shapes. None of this was expressible while the transition held a
     * single action.
     *
     * @return the built state machine, which owns a pool and must be closed
     */
    public static StateMachine<Order> transitionSequenceShapes() {
        return Transflux.defineStateMachine(Order.class)
            .withStateResolver(o -> o.state)
            .withStateApplier((o, s) -> o.state = s)
            .step("record", OrderCtx.class, new RecordingStep())
            .step("notify", NotifyCtx.class, new NotifyStep())
            .state("s1")
            .transition("t", "s1", "s2", OrderCtx.class, t -> t
                // several members in a row, which the single-action slot could not hold
                .run("record")
                .run("notify", (order, parent) -> new NotifyCtx(parent.orderId))
                .run("notify", (order, parent) -> new NotifyCtx(parent.orderId),
                     (parent, notify) -> parent.receipt = notify.receipt)

                // declarations, inheriting the transition's context
                .step("inline", (order, ctx, view) -> order.trail.add("inline:" + ctx.orderId))
                .step("configured", st -> st.using(new RecordingStep()))
                .operation("group", c -> c.step("grouped", new RecordingStep()))
                .choice("route", choice -> choice
                    .branch("taken", b -> b
                        .condition("always", (order, ctx) -> true)
                        .step("branch-member", new RecordingStep())))

                // a step written against a supertype of the transition's context
                .step("widened", new IgnoresContext()))
            .state("s2")
            .build();
    }

    /**
     * The member grammar at a transition's async actions: every form a body takes, written in the
     * tail behind a synchronous body.
     *
     * @return the built state machine, which owns a pool and must be closed
     */
    public static StateMachine<Order> asyncActionsShapes() {
        return Transflux.defineStateMachine(Order.class)
            .withStateResolver(o -> o.state)
            .withStateApplier((o, s) -> o.state = s)
            .step("record", OrderCtx.class, new RecordingStep())
            .step("notify", NotifyCtx.class, new NotifyStep())
            .state("s1")
            .transition("t", "s1", "s2", OrderCtx.class, t -> t
                .step("commit", (order, ctx, view) -> order.trail.add("commit"))
                .asyncActions(tail -> tail
                    .run("record")
                    .run("notify", (order, parent) -> new NotifyCtx(parent.orderId))
                    .step("a-inline", (order, ctx, view) -> order.trail.add("a-inline:" + ctx.orderId))
                    .step("a-configured", st -> st.using(new RecordingStep()))
                    .operation("a-group", g -> g.step("a-grouped", new RecordingStep()))
                    .choice("a-route", choice -> choice
                        .branch("a-taken", b -> b
                            .condition("a-always", (order, ctx) -> true)
                            .step("a-branch-member", new RecordingStep())))
                    .step("a-widened", new IgnoresContext())))
            .state("s2")
            .build();
    }

    /** An action that answers for its own rollback, the dynamic compensation channel. */
    public static final class SelfCompensatingStep implements Step<Order, OrderCtx> {
        @Override
        public void execute(Order order, OrderCtx ctx, Transition t) {
            order.trail.add("self-compensating");
        }

        @Override
        public Compensation<Order, OrderCtx> getCompensation(Order order, OrderCtx ctx) {
            return (o, c, f) -> o.trail.add("-self-compensated");
        }
    }

    /** A full condition, the three-argument contract a lambda of lower arity cannot be mistaken for. */
    public static final class OrderIsOpen implements Condition<Order, Object> {
        @Override
        public boolean test(Order order, Object ctx, Transition transition) {
            return "s1".equals(order.state) && "t".equals(transition.getId());
        }
    }

    /** A predicate class, the instance form of the one-argument lambda. */
    public static final class OrderHasLabel implements Predicate<Order> {
        @Override
        public boolean test(Order order) {
            return order.label() != null;
        }
    }

    /** A state listener written as a class, reading every component of its payload. */
    public static final class StateAudit implements StateListener<Order> {
        @Override
        public void onState(Order order, Object ctx, StateChange change) {
            order.trail.add(change.phase() + ":" + change.state().getId()
                                + ":" + change.transition().getId());
        }
    }

    /** A transition listener typed to the transition's context, reading the origin off the payload. */
    public static final class TransitionAudit implements TransitionListener<Order, OrderCtx> {
        @Override
        public void onTransition(Order order, OrderCtx ctx, TransitionExecution<Order> execution) {
            Trigger firedBy = execution.firedBy();
            order.trail.add(execution.phase() + ":" + execution.transition().getId()
                                + ":" + (firedBy == null ? "direct" : firedBy.getId())
                                + ":" + (execution.result() == null ? "-" : execution.result().success()));
        }
    }

    /** The global counterpart: a registration spanning transitions takes an {@code Object} context. */
    public static final class AnyTransitionAudit implements TransitionListener<Order, Object> {
        @Override
        public void onTransition(Order order, Object ctx, TransitionExecution<Order> execution) {
            order.trail.add("any:" + execution.phase());
        }
    }

    /** An action listener written as a class, reading every component of its payload. */
    public static final class ActionAudit implements ActionListener<Order, OrderCtx> {
        @Override
        public void onAction(Order order, OrderCtx ctx, ActionExecution execution) {
            order.trail.add(execution.phase() + ":" + execution.path() + ":" + execution.kind()
                                + ":" + execution.actionId() + ":" + execution.transition().getId()
                                + ":" + (execution.error() == null) + ":" + (execution.duration() == null));
        }
    }

    /** An action against the shared trait, so a machine for either entity can register it. */
    public static final class TrackStep implements Step<Trackable, Object> {
        @Override
        public void execute(Trackable entity, Object ctx, Transition view) {
            entity.trail().add("tracked");
        }
    }

    /** A compensation against the trait, attached to a step declared on either machine. */
    public static final class UntrackCompensation implements Compensation<Trackable, Object> {
        @Override
        public void compensate(Trackable entity, Object ctx, Throwable failure) {
            entity.trail().add("untracked");
        }
    }

    /** A condition against the trait. */
    public static final class IsTracked implements Condition<Trackable, Object> {
        @Override
        public boolean test(Trackable entity, Object ctx, Transition transition) {
            return entity.currentState() != null;
        }
    }

    /** A state listener against the trait. */
    public static final class TrackedStateAudit implements StateListener<Trackable> {
        @Override
        public void onState(Trackable entity, Object ctx, StateChange change) {
            entity.trail().add("state:" + change.phase());
        }
    }

    /** A transition listener against the trait. */
    public static final class TrackedTransitionAudit implements TransitionListener<Trackable, Object> {
        @Override
        public void onTransition(Trackable entity, Object ctx, TransitionExecution<Trackable> execution) {
            entity.trail().add("transition:" + execution.phase());
        }
    }

    /** An action listener against the trait. */
    public static final class TrackedActionAudit implements ActionListener<Trackable, Object> {
        @Override
        public void onAction(Trackable entity, Object ctx, ActionExecution execution) {
            entity.trail().add("action:" + execution.phase());
        }
    }

    /**
     * Every condition attachment form on a transition and every trigger declaration form, on the
     * pass-through {@code transition} form that declares no context. The condition family is the
     * resolution-sensitive one: instance, two-argument lambda, one-argument lambda, method
     * reference and expression all live under one name.
     *
     * @return the built state machine
     */
    public static StateMachine<Order> conditionAndTriggerShapes() {
        return Transflux.defineStateMachine(Order.class)
            .withVersion("1.0.0")
            .withStateResolver(o -> o.state)
            .withStateApplier((o, s) -> o.state = s)
            .condition("registered-open", o -> "s1".equals(o.state))
            .state("s1")
            .transition("t", "s1", "s2", t -> t
                .preCondition("registered-open")
                .preCondition("pre-instance", new OrderIsOpen())
                .preCondition("pre-bi", (order, ctx) -> order.label() != null)
                .preCondition("pre-lambda", order -> order.label() != null)
                .preCondition("pre-class", new OrderHasLabel())
                .preCondition("pre-method-ref", JavaDslSurface::isOpen)
                .preCondition("pre-expression", spel("state == 's1'"))
                .preCondition(spel("state == 's1'"))
                .postCondition("registered-open")
                .postCondition("post-instance", new OrderIsOpen())
                .postCondition("post-bi", (order, ctx) -> true)
                .postCondition("post-lambda", order -> true)
                .postCondition("post-expression", spel("state == 's1'"))
                .postCondition(spel("#transition.id == 't'"))

                .manualTrigger("pay-now")
                .manualTrigger("pay-checked", mt -> mt
                    .preCondition("registered-open")
                    .preCondition("mt-lambda", order -> true)
                    .preCondition("mt-expression", spel("state == 's1'"))
                    .preCondition(spel("state == 's1'")))
                .eventTrigger("on-paid", e -> e.withEventId("PAID"))
                .eventTrigger("on-settled", e -> e.withEventId("SETTLED"))
                .eventTrigger("on-refund-expr", et -> et
                    .withEventId("REFUND")
                    .filter(spel("#event == 'full'")))
                .eventTrigger("on-refund-payload", et -> et
                    .withEventId("REFUND")
                    .filter(event -> "partial".equals(event)))
                .eventTrigger("on-refund-entity", et -> et
                    .withEventId("REFUND")
                    .filter((order, event) -> order.label().equals(event)))
                .eventTrigger("on-mapped", et -> et
                    .withEventId("MAPPED")
                    .mapping(new OrderCtxFromEvent()))
                .dataTrigger("when-flagged", dt -> dt
                    .condition("flagged", order -> order.trail.contains("flag"))
                    .mapping((order, none) -> new OrderCtx()))
                .dataTrigger("when-registered", dt -> dt.condition("registered-open"))
                .dataTrigger("when-expression", dt -> dt.condition(spel("state == 's1'")))
                .dataTrigger("when-named-expression", dt -> dt.condition("open", spel("state == 's1'")))
                .dataTrigger("when-instance", dt -> dt.condition("instance", new OrderIsOpen()))

                .step("pay", (order, ctx, view) -> order.trail.add("pay")))
            .state("s2")
            .build();
    }

    /**
     * Every listener hook, per owner and global, in both the instance and the configurer form. The
     * instance form takes a three-argument lambda and the configurer a one-argument one, which is
     * what keeps the two apart.
     *
     * @return the built state machine
     */
    public static StateMachine<Order> listenerHookShapes() {
        return Transflux.defineStateMachine(Order.class)
            .withStateResolver(o -> o.state)
            .withStateApplier((o, s) -> o.state = s)
            .onAnyStateEntry("g-entry", new StateAudit())
            .onAnyStateExit("g-exit", l -> l.using(new StateAudit()))
            .onAnyTransitionStart("g-start", l -> l.using(new AnyTransitionAudit()))
            .onAnyTransitionComplete("g-complete", new AnyTransitionAudit())
            .onAnyTransitionError("g-error", new AnyTransitionAudit())
            .onAnyTransitionError("g-error-cfg", l -> l
                .using((order, ctx, execution) -> order.trail.add("g-error-cfg")))
            .onAnyTransitionRejected("g-rejected", new AnyTransitionAudit())
            .onAnyTransitionRejected("g-rejected-cfg", l -> l
                .using((order, ctx, execution) -> order.trail.add("g-rejected-cfg")))
            .onAnyActionStart("g-action-start", l -> l
                .using((order, ctx, execution) -> order.trail.add("g-action-start")))
            .onAnyActionComplete("g-action-complete",
                                 (order, ctx, execution) -> order.trail.add("g-action-complete"))
            .onAnyActionComplete("g-action-complete-cfg", l -> l
                .using((order, ctx, execution) -> order.trail.add("g-action-complete-cfg")))
            .onAnyActionError("g-action-error",
                              (order, ctx, execution) -> order.trail.add("g-action-error"))
            .onAnyActionError("g-action-error-cfg", l -> l
                .using((order, ctx, execution) -> order.trail.add("g-action-error-cfg")))
            .step("record", OrderCtx.class, step -> step
                .using(new RecordingStep())
                .onStart("a-start", new ActionAudit())
                .onStart("a-start-cfg", l -> l.using(new ActionAudit()))
                .onComplete("a-complete", new ActionAudit())
                .onError("a-error", (order, ctx, execution) -> order.trail.add("a-error"))
                .onError("a-error-cfg", l -> l
                    .using(new ActionAudit())))
            .state("s1", s -> s
                .onEntry("s-entry", new StateAudit())
                .onEntry("s-entry-lambda", (order, ctx, change) -> order.trail.add("s-entry-lambda"))
                .onEntry("s-entry-cfg", l -> l.using(new StateAudit()))
                .onExit("s-exit", (order, ctx, change) -> order.trail.add("s-exit")))
            .transition("t", "s1", "s2", OrderCtx.class, t -> t
                .onStart("t-start", new TransitionAudit())
                .onStart("t-start-cfg", l -> l.using(new TransitionAudit()))
                .onComplete("t-complete", (order, ctx, execution) -> order.trail.add("t-complete"))
                .onComplete("t-complete-cfg", l -> l.using(new TransitionAudit()))
                .onError("t-error", new TransitionAudit())
                .onError("t-error-cfg", l -> l
                    .using(new TransitionAudit()))
                .onRejected("t-rejected", (order, ctx, execution) -> order.trail.add("t-rejected"))
                .onRejected("t-rejected-cfg", l -> l.using(new TransitionAudit()))
                .run("record"))
            .state("s2")
            .build();
    }

    /**
     * Registration shapes the other fixtures leave out: an action that supplies its own compensation;
     * a route compensation written as a method reference, on a container whose chain carries on
     * afterwards; a choice's no-match behaviour; and a branch condition in its one-argument and class
     * forms.
     *
     * @return the built state machine
     */
    public static StateMachine<Order> registrationShapes() {
        // the no-argument entry point needs the witness: T is not inferable at the receiver
        return Transflux.defineStateMachine(Order.class)
            .withStateResolver(o -> o.state)
            .withStateApplier((o, s) -> o.state = s)
            .step("notify", NotifyCtx.class, new NotifyStep())
            .state("s1")
            .transition("t", "s1", "s2", OrderCtx.class, t -> t
                .step("self-compensating", new SelfCompensatingStep())
                .operation("routed", op -> op
                    .forException(IllegalStateException.class, JavaDslSurface::undoIllegal)
                    .withCompensation((order, ctx, failure) -> order.trail.add("-routed"))
                    .run("notify", new NotifyFromOrder()))
                .choice("route", choice -> choice
                    .withNoMatchBehavior(NoMatchBehavior.SILENT)
                    .branch("labelled", b -> b
                        .condition("is-labelled", new OrderHasLabel())
                        .step("labelled-member", (order, ctx, view) -> order.trail.add("labelled")))
                    .branch("open", b -> b
                        .condition("is-open", order -> "s1".equals(order.state))
                        .step("open-member", (order, ctx, view) -> order.trail.add("open")))))
            .state("s2")
            .build();
    }

    /**
     * The host-side entry points and the accessors on what they return, against
     * {@link #conditionAndTriggerShapes()}. Every transition there leaves {@code s1}, so the entity
     * is put back between calls.
     *
     * @return one line per call, for the spec to assert on
     */
    public static List<String> hostEntryPoints() {
        List<String> outcomes = new ArrayList<>();
        try (StateMachine<Order> sm = conditionAndTriggerShapes()) {
            Order order = new Order();
            Object ctx = new OrderCtx();

            StateMachine.EntityBinding<Order> binding = sm.entity(order);
            outcomes.add("canTransitionTo:" + binding.canTransitionTo("s2")
                             + ":" + binding.canTransitionTo("s2", ctx));
            outcomes.add("canFire:" + binding.canFire("pay-now") + ":" + binding.canFire("pay-checked", ctx));
            outcomes.add("canExecute:" + binding.canExecute("t") + ":" + binding.canExecute("t", ctx));
            outcomes.add("availableTransitions:" + ids(binding.availableTransitions())
                             + ":" + ids(binding.availableTransitions(ctx)));

            outcomes.add("transitionTo:" + reset(order, sm.entity(order).transitionTo("s2")));
            outcomes.add("execute:" + reset(order, sm.entity(order).execute("t")));
            outcomes.add("transitionTo-ctx:" + reset(order, sm.entity(order).transitionTo("s2", ctx)));
            outcomes.add("execute-ctx:"
                             + reset(order, sm.entity(order).execute("t", ctx)));
            outcomes.add("fire:" + reset(order, sm.entity(order).fire("pay-now")));
            outcomes.add("fire-ctx:" + reset(order, sm.entity(order).fire("pay-checked", ctx)));

            ProcessResult<Order> paid = sm.entity(order).processEvent("PAID", "payload");
            outcomes.add("processEvent:" + paid.fired() + ":" + paid.firedTriggerId().orElseThrow()
                             + ":" + reset(order, paid.result().orElseThrow()));
            ProcessResult<Order> mapped = sm.entity(order).processEvent("MAPPED", "payload");
            outcomes.add("processEvent-mapped:" + mapped.fired() + ":" + mapped.firedTriggerId().orElseThrow()
                             + ":" + reset(order, mapped.result().orElseThrow()));
            ProcessResult<Order> unknown = sm.entity(order).processEvent("UNKNOWN", null);
            outcomes.add("processEvent-unknown:" + unknown.fired() + ":" + unknown.firedTriggerId().orElse(null)
                             + ":" + unknown.result().isPresent());
            ProcessResult<Order> changed = sm.entity(order).processDataChange();
            outcomes.add("processDataChange:" + changed.firedTriggerId().orElseThrow()
                             + ":" + reset(order, changed.result().orElseThrow()));
        }
        return outcomes;
    }

    /**
     * A transition a pre-condition rejects, described through {@link #describeRefusal(Throwable)}.
     *
     * @return the ids read off the reported error
     */
    public static String refusalIds() {
        try (StateMachine<Order> sm = Transflux.defineStateMachine(Order.class)
            .withStateResolver(o -> o.state)
            .state("s1")
            .transition("t", "s1", "s2", t -> t.preCondition("never", order -> false))
            .state("s2")
            .build()) {
            return describeRefusal(sm.entity(new Order()).transitionTo("s2").error());
        }
    }

    /**
     * A transition a choice declared to fail on no match refuses, described through
     * {@link #describeRefusal(Throwable)}.
     *
     * @return the path and id read off the reported error
     */
    public static String noMatchRefusalIds() {
        try (StateMachine<Order> sm = Transflux.defineStateMachine(Order.class)
            .withStateResolver(o -> o.state)
            .state("s1")
            .transition("t", "s1", "s2", t -> t
                .operation("op", op -> op
                    .choice("route", choice -> choice
                        .branch("never", b -> b
                            .condition("no", order -> false)
                            .step("unreached", (order, ctx, view) -> order.trail.add("unreached")))
                        .withNoMatchBehavior(NoMatchBehavior.ERROR))))
            .state("s2")
            .build()) {
            return describeRefusal(sm.entity(new Order()).transitionTo("s2").error());
        }
    }

    /**
     * The ids a host reads off a framework refusal instead of parsing its message.
     *
     * @param error a transition's reported error
     *
     * @return the ids it carries, or its class name when it is not a framework refusal
     */
    public static String describeRefusal(Throwable error) {
        if (error instanceof TransfluxConditionException condition) {
            return condition.getConditionId() + ":" + condition.getRole() + ":" + condition.getTransitionId();
        }
        if (error instanceof TransfluxNoMatchException noMatch) {
            return noMatch.getChoicePath() + ":" + noMatch.getChoiceId();
        }
        if (error instanceof TransfluxContextException context) {
            return context.getSubjectId();
        }
        return error.getClass().getName();
    }

    /**
     * One set of components, each written against {@link Trackable}, registered on a machine for
     * {@link Order} and on one for {@link Shipment} - the same instances both times. Before the
     * entity type accepted a supertype, sharing them meant writing every component as a generic
     * class.
     *
     * @return the two built machines, the one for orders first
     */
    public static List<StateMachine<? extends Trackable>> sharedAcrossEntityTypes() {
        return List.of(trackedMachine(Order.class), trackedMachine(Shipment.class));
    }

    /**
     * The state machine's own metadata, declared on the definition and read back off the built
     * machine, alongside an expression that passes the entity whole through {@code #entity} - the
     * root has no other spelling a method call can use.
     *
     * @return the two accessors and the transition's outcome, joined
     */
    public static String stateMachineMetadata() {
        try (StateMachine<Order> sm = Transflux.defineStateMachine(Order.class)
            .withId("orders")
            .withVersion("3")
            .withClassLoader(JavaDslSurface.class.getClassLoader())
            .withStateResolver(o -> o.state)
            .withStateApplier((o, next) -> o.state = next)
            .condition("labelled", spel("T(org.transflux.dsl.JavaDslSurface).hasLabel(#entity)"))
            .state("s1")
            .transition("t", "s1", "s2", t -> t.preCondition("labelled"))
            .state("s2")
            .build()) {

            boolean fired = sm.entity(new Order()).transitionTo("s2").success();
            return sm.getId() + ":" + sm.getVersion() + ":" + fired;
        }
    }

    /**
     * Hot-swap: a state machine built from one definition, driven, handed a topologically different
     * one, and driven again. The entity type is the only thing the two have to agree on.
     *
     * @return the generation before and after the swap, and the trail both versions wrote, joined
     */
    public static String definitionReplacement() {
        try (StateMachine<Order> sm = tinyDefinition("first", "s2").build()) {
            Order order = new Order();
            sm.entity(order).transitionTo("s2");
            long before = sm.getGeneration();

            // A different target state, a different step, a different version - same Order.class.
            long after = sm.replaceDefinition(tinyDefinition("second", "s3"));
            sm.entity(order).transitionTo("s1");
            sm.entity(order).transitionTo("s3");

            return before + ":" + after + ":" + String.join(",", order.trail);
        }
    }

    /** Reachable from SpEL by name, so {@code #entity} has somewhere to be passed whole. */
    public static boolean hasLabel(Order order) {
        return order.label() != null;
    }

    /**
     * A component library attached through {@code include}: a generic method, written as a method
     * reference, registering into any machine whose entity is {@link Trackable}.
     *
     * @return the trail the library's step left
     */
    public static List<String> includeShape() {
        try (StateMachine<Order> sm = Transflux.defineStateMachine(Order.class)
            .withStateResolver(o -> o.state)
            .withStateApplier((o, next) -> o.state = next)
            .include(JavaDslSurface::trackingLibrary)
            .state("s1")
            .transition("t", "s1", "s2", t -> t.run("library-track"))
            .state("s2")
            .build()) {

            Order order = new Order();
            sm.entity(order).transitionTo("s2");
            return order.trail;
        }
    }

    /**
     * A bean resolver written as a map's method reference, reached by an expression condition.
     *
     * @return whether the transition the condition guards ran
     */
    public static boolean beanResolverShape() {
        Map<String, Object> beans = Map.of("limit", 5);
        try (StateMachine<Order> sm = Transflux.defineStateMachine(Order.class)
            .withStateResolver(o -> o.state)
            .withStateApplier((o, next) -> o.state = next)
            .withBeanResolver(beans::get)
            .state("s1")
            .transition("t", "s1", "s2", t -> t.preCondition("limit-ok", spel("@limit > 3")))
            .state("s2")
            .build()) {

            return sm.entity(new Order()).transitionTo("s2").success();
        }
    }

    /**
     * An execution id factory written as a lambda, read back off a step's view and off the result.
     *
     * @return the id the step saw and the id the result carries, joined
     */
    public static String executionIdShape() {
        AtomicInteger counter = new AtomicInteger();
        try (StateMachine<Order> sm = Transflux.defineStateMachine(Order.class)
            .withStateResolver(o -> o.state)
            .withStateApplier((o, next) -> o.state = next)
            .withExecutionIdFactory(() -> "req-" + counter.incrementAndGet())
            .state("s1")
            .transition("t", "s1", "s2", t -> t
                .step("seen", (o, c, transition) -> o.trail.add(transition.getExecutionId())))
            .state("s2")
            .build()) {

            Order order = new Order();
            TransitionResult<Order> result = sm.entity(order).transitionTo("s2");
            return order.trail.get(0) + "|" + result.executionId();
        }
    }

    /**
     * A transition leaving several states, in both context shapes.
     *
     * @return the source state each execution reported, joined
     */
    public static String severalSourceShapes() {
        try (StateMachine<Order> sm = Transflux.defineStateMachine(Order.class)
            .withStateResolver(o -> o.state)
            .withStateApplier((o, next) -> o.state = next)
            .state("s1")
            .state("s2")
            .state("s3")
            .transition("to-s3", List.of("s1", "s2"), "s3", t -> { })
            .transition("back", List.of("s3"), "s2", OrderCtx.class, t -> { })
            .build()) {

            Order order = new Order();
            return sm.entity(order).transitionTo("s3").sourceStateId()
                + ":" + sm.entity(order).transitionTo("s2", new OrderCtx()).sourceStateId()
                + ":" + sm.entity(order).transitionTo("s3").sourceStateId();
        }
    }

    /**
     * Every trigger registration form, and the by-id attachment that shares one across transitions.
     * One manual trigger sits on two transitions leaving different states, so {@code fire(id)}
     * picks between them by the entity's current state.
     *
     * @return the two transitions the shared trigger fired, the event and data triggers that fired, the
     *         transition the typed manual trigger fired, and whether the guarded one succeeded, joined
     */
    public static String sharedTriggerShapes() {
        try (StateMachine<Order> sm = Transflux.defineStateMachine(Order.class)
            .withStateResolver(o -> o.state)
            .withStateApplier((o, next) -> o.state = next)
            // bare: no pre-conditions, registered against Object, so it attaches to any transition
            .manualTrigger("cancel")
            // untyped, with a pre-condition, which rejects from s1
            .manualTrigger("guarded-cancel", t -> t.preCondition(spel("state == 's2'")))
            // typed: the build checks this context against every transition attaching it
            .eventTrigger("settled", OrderCtx.class, t -> t
                .withEventId("SETTLED")
                .filter(spel("#event == 'ok'"))
                .mapping((order, event) -> new OrderCtx()))
            .dataTrigger("swept", t -> t.condition(spel("state == 's1'")))
            .eventTrigger("untyped-event", t -> t.withEventId("ANY"))
            .dataTrigger("typed-data", OrderCtx.class, t -> t
                .condition(spel("state == 's1'"))
                .mapping((order, none) -> new OrderCtx()))
            .manualTrigger("typed-manual", OrderCtx.class, t -> { })
            .state("s1")
            .transition("from-s1", "s1", "s2", OrderCtx.class, t -> t
                .trigger("cancel")
                .trigger("guarded-cancel")
                .trigger("settled")
                .trigger("typed-data")
                .trigger("typed-manual"))
            .state("s2")
            // untyped and unmapped, so it attaches to a transition declaring no context
            .transition("from-s2", "s2", "s3", t -> t
                .trigger("cancel")
                .trigger("untyped-event")
                .trigger("swept"))
            .state("s3")
            .build()) {

            Order order = new Order();
            String first = sm.entity(order).fire("cancel", new OrderCtx()).transitionId();
            String second = sm.entity(order).fire("cancel").transitionId();
            Order inS2 = new Order();
            inS2.state = "s2";
            String event = sm.entity(inS2).processEvent("ANY", null).firedTriggerId().orElseThrow();
            String data = sm.entity(new Order()).processDataChange().firedTriggerId().orElseThrow();
            String typed = sm.entity(new Order()).fire("typed-manual", new OrderCtx()).transitionId();
            boolean guarded = sm.entity(new Order()).fire("guarded-cancel", new OrderCtx()).success();

            return first + ":" + second + ":" + event + ":" + data + ":" + typed + ":" + guarded;
        }
    }

    /**
     * Every listener registration form and every one-argument hook that attaches one by id. One
     * registration serves a transition hook, an action hook and a state-machine-wide hook at once.
     *
     * @return the ids the attached listeners recorded, joined
     */
    public static String listenerRegistrationShapes() {
        Order order = new Order();
        try (StateMachine<Order> sm = Transflux.defineStateMachine(Order.class)
            .withStateResolver(o -> o.state)
            .withStateApplier((o, next) -> o.state = next)
            .step("record", OrderCtx.class, new RecordingStep())
            // instance and configurer forms, untyped and typed
            .stateListener("state-audit", new StateAudit())
            .stateListener("state-configured", l -> l.using(new StateAudit()))
            .transitionListener("any-transition", new AnyTransitionAudit())
            .transitionListener("typed-transition", OrderCtx.class, new TransitionAudit())
            .transitionListener("configured-transition", l -> l.using(new AnyTransitionAudit()))
            .actionListener("typed-action", OrderCtx.class, new ActionAudit())
            .actionListener("configured-action", l -> l.withAsync().using((o, ctx, x) -> { }))
            .transitionListener("typed-transition-cfg", OrderCtx.class,
                                l -> l.using((o, ctx, x) -> o.trail.add("typed-transition-cfg")))
            .actionListener("untyped-action", (o, ctx, x) -> o.trail.add("untyped-action"))
            .actionListener("typed-action-cfg", OrderCtx.class,
                            l -> l.using((o, ctx, x) -> o.trail.add("typed-action-cfg")))
            .stateListener("exit-audit", (o, ctx, change) -> o.trail.add("exit-audit"))
            // a typed instance as an implicitly-typed lambda, typed against the context it names
            .transitionListener("typed-transition-lambda", OrderCtx.class,
                                (o, ctx, x) -> o.trail.add("typed-transition-lambda:" + ctx.orderId))
            .actionListener("typed-action-lambda", OrderCtx.class,
                            (o, ctx, x) -> o.trail.add("typed-action-lambda:" + ctx.orderId))
            // attached state-machine-wide by id
            .onAnyTransitionStart("any-transition")
            .onAnyTransitionComplete("any-transition")
            .onAnyTransitionError("any-transition")
            .onAnyStateEntry("state-audit")
            .onAnyStateExit("exit-audit")
            .onAnyActionStart("untyped-action")
            .state("s1", s -> s
                .onExit("state-audit")
                .onEntry("state-configured"))
            .transition("t", "s1", "s2", OrderCtx.class, t -> t
                .onStart("typed-transition")
                .onStart("typed-transition-cfg")
                .onComplete("typed-transition-lambda")
                .onError("configured-transition")
                // the hooks ActionDef declares once keep each chain on its own def type
                .step("tracked", step -> step
                    .onStart("typed-action")
                    .onComplete("typed-action-lambda")
                    .onError("configured-action")
                    .using(new RecordingStep()))
                .operation("audited", op -> op
                    .onStart("typed-action-cfg")
                    .onComplete("typed-action-cfg")
                    .onError("typed-action-cfg")
                    .run("record"))
                .choice("routed", cs -> cs
                    .onStart("typed-action-cfg")
                    .onComplete("typed-action-cfg")
                    .onError("typed-action-cfg")
                    .branch("always", b -> b.condition(spel("true")).run("record"))))
            .state("s2")
            .build()) {

            sm.entity(order).transitionTo("s2", new OrderCtx());
            // The phases alone: enough to pin that every attachment fired, without restating the
            // payload fields the listener classes already assert elsewhere.
            return order.trail.stream()
                              .map(line -> line.split(":")[0])
                              .collect(Collectors.joining(","));
        }
    }

    /**
     * A transition its pre-condition rejects, observed at both rejected hooks in every form: in
     * place as an instance and through a configurer, and a registration attached by id.
     *
     * @return what the listeners recorded, joined
     */
    public static String rejectedListenerShapes() {
        Order order = new Order();
        try (StateMachine<Order> sm = Transflux.defineStateMachine(Order.class)
            .withStateResolver(o -> o.state)
            .withStateApplier((o, next) -> o.state = next)
            .transitionListener("typed-rejected", OrderCtx.class,
                                (o, ctx, x) -> o.trail.add("typed-rejected:" + x.phase()))
            .transitionListener("any-rejected", new AnyTransitionAudit())
            .onAnyTransitionRejected("g-rejected", (o, ctx, x) -> o.trail.add("g-rejected"))
            .onAnyTransitionRejected("g-rejected-cfg", l -> l.using((o, ctx, x) -> o.trail.add("g-rejected-cfg")))
            .onAnyTransitionRejected("any-rejected")
            .state("s1")
            .transition("t", "s1", "s2", OrderCtx.class, t -> t
                .preCondition("never", (o, ctx) -> false)
                .onStart("never-started", (o, ctx, x) -> o.trail.add("started"))
                .onRejected("t-rejected", (o, ctx, x) -> o.trail.add("t-rejected:" + x.result().success()))
                .onRejected("t-rejected-cfg", l -> l.using(new TransitionAudit()))
                .onRejected("typed-rejected"))
            .state("s2")
            .build()) {

            sm.entity(order).transitionTo("s2", new OrderCtx());
            return String.join(",", order.trail);
        }
    }

    /**
     * One listener instance declared in place at a transition's three hooks under one id, which
     * each hook holds on its own, and the same id declared again on a step: an id declared in place
     * claims nothing beyond its hook.
     *
     * @return what the listeners recorded, joined
     */
    public static String inPlaceListenerShapes() {
        Order order = new Order();
        TransitionListener<Order, OrderCtx> audit = (o, ctx, x) -> o.trail.add("transition-" + x.phase());
        try (StateMachine<Order> sm = Transflux.defineStateMachine(Order.class)
            .withStateResolver(o -> o.state)
            .withStateApplier((o, next) -> o.state = next)
            .state("s1")
            .transition("t", "s1", "s2", OrderCtx.class, t -> t
                .onStart("audit", audit)
                .onComplete("audit", audit)
                .onError("audit", audit)
                .step("tracked", step -> step
                    .onStart("audit", (o, ctx, x) -> o.trail.add("action-" + x.phase()))
                    .using((o, ctx, tr) -> o.trail.add("body"))))
            .state("s2")
            .build()) {

            sm.entity(order).transitionTo("s2", new OrderCtx());
            return String.join(",", order.trail);
        }
    }

    /**
     * A component factory written as a lambda, beside the reflective default it would wrap.
     *
     * @return the class of what each factory created, joined
     */
    public static String componentFactoryShapes() {
        ComponentFactory reflective = ComponentFactory.reflective();
        ComponentFactory handOut = type -> type == TrackStep.class ? TRACK_STEP : reflective.create(type);
        return handOut.create(TrackStep.class).getClass().getSimpleName() + ":"
            + (handOut.create(TrackStep.class) == TRACK_STEP) + ":"
            + handOut.create(OrderIsOpen.class).getClass().getSimpleName();
    }

    private static boolean isOpen(Order order) {
        return "s1".equals(order.state);
    }

    private static <T extends Trackable> void trackingLibrary(StateMachineDef<T> def) {
        def.step("library-track", TRACK_STEP);
    }

    private static void undoIllegal(Order order, OrderCtx ctx, Throwable failure) {
        order.trail.add("-illegal:" + failure.getMessage());
    }

    private static List<String> ids(List<Transition> transitions) {
        return transitions.stream().map(Transition::getId).toList();
    }

    private static String reset(Order order, TransitionResult<Order> result) {
        String summary = result.success() + ":" + result.sourceStateId()
            + ">" + result.targetStateId() + ":" + result.transitionId()
            + ":" + result.executedPath().size() + ":" + result.compensatedPath().size()
            + ":" + (result.error() == null) + ":" + (result.entity() == order)
            + ":" + (result.duration() != null);
        order.state = "s1";
        return summary;
    }

    private static <T extends Trackable> StateMachine<T> trackedMachine(Class<T> entityType) {
        return Transflux.defineStateMachine(entityType)
            .withStateResolver(TRACKED_RESOLVER)
            .withStateApplier(TRACKED_APPLIER)
            .step("track", TRACK_STEP)
            .condition("tracked", IS_TRACKED)
            // an implicitly-typed lambda still infers the entity type rather than the wildcard
            .condition("has-trail", entity -> entity.trail() != null)
            .onAnyStateEntry("any-state", new TrackedStateAudit())
            .onAnyTransitionStart("any-transition", new TrackedTransitionAudit())
            .onAnyActionStart("any-action", new TrackedActionAudit())
            .state("s1", s -> s
                .onExit("on-exit", new TrackedStateAudit()))
            .transition("t", "s1", "s2", t -> t
                .preCondition("tracked")
                .preCondition("has-trail")
                .onStart("on-start", new TrackedTransitionAudit())
                .run("track")
                .step("inline-track", TRACK_STEP)
                .step("compensated", step -> step
                    .using(TRACK_STEP)
                    .withCompensation(new UntrackCompensation())
                    .onStart("on-action", new TrackedActionAudit())))
            .state("s2")
            .build();
    }

    /**
     * A one-transition definition, left unbuilt so it can be handed to
     * {@link StateMachine#replaceDefinition(StateMachineDef)}.
     *
     * @param tag what the transition's step writes to the entity's trail
     * @param target the state the transition leads to
     *
     * @return the definition
     */
    private static StateMachineDef<Order> tinyDefinition(String tag, String target) {
        return Transflux.defineStateMachine(Order.class)
            .withVersion(tag)
            .withStateResolver(o -> o.state)
            .withStateApplier((o, next) -> o.state = next)
            .state("s1")
            .transition("t", "s1", target, t -> t
                .step("mark", (order, ctx, view) -> order.trail.add(tag)))
            .state("s2")
            .transition("back", "s2", "s1", t -> { })
            .state("s3");
    }
}
