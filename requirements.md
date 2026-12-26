# Transflux - Microflow Orchestration Library Requirements

## 1. Overview

Transflux is a lightweight microflow orchestration library designed to automate the coordination of state changes for business entities. The library focuses on the logic and execution of transitions themselves — handling dependencies, sequencing, error handling, and compensations during state changes — rather than just defining states or managing long-term processes.

### 1.1 Problem Statement

Many business entities can be modeled as finite-state machines, with different states attached to different lifecycle stages. However, most applications implement these state machines from scratch using plain Java code and custom abstractions, leading to:
- Unique low-level code that reduces reliability and scalability
- Difficulty in understanding, extending, and maintaining services
- Lack of standardization across different entity types

### 1.2 Solution Goals

Transflux aims to provide a standard framework for finite-state machine entities and associated transition workflows that is:
- Lightweight and non-imposing, easily integrating with existing codebases
- Embedded and fully local to the application instance
- Built on existing persistence models without requiring its own storage
- Capable of orchestrating complex transitions with error compensation (similar to the Saga pattern)
- Supportive of reusable components (steps, triggers, listeners)
- Comes with DSL support for both declarative and programmatic definitions

### 1.3 Non-Goals for 1.0

The following are explicitly **out of scope** for the 1.0 release. Several are tracked as Post-1.0 themes in §7.2; some are not on the roadmap at all. These non-goals shape the size and complexity of the 1.0 deliverable and should be cited whenever scope creep is proposed.

- **No persistence.** Transflux never owns or persists entity state. The host application is responsible for loading entities into memory, providing the framework with the means to read and apply state on a single in-memory instance, and persisting (or discarding) the result. Some transitions may be purely transient — "the road is the goal" — and the host is free to discard the entity post-transition.
- **No scheduler.** The library has no internal scheduler, timer, or background thread that polls for work or evaluates triggers automatically. All evaluation is host-initiated.
- **No automatic data-change detection.** Data-based triggers in 1.0 are evaluated only on explicit `processDataChange()` calls from the host. No ORM hooks, no field watchers.
- **No distributed coordination.** No clustering, no distributed locks, no cluster-aware triggers, no cross-node state synchronization. Transflux runs in a single JVM and treats entities as in-memory objects.
- **No long-running / durable executions.** A transition is an in-process operation that begins and completes (or fails and compensates) within a single JVM lifetime. There is no checkpoint/resume capability. Hot-swap of the state machine *definition* is supported (§2.7); a single execution still runs to completion atomically against the snapshot active at its start, regardless of any definition swaps that happen mid-execution.
- **No UI or workflow editor.** Visualization, diagrams, and editing tools are not part of the library deliverable. IDE plugin tooling is tracked separately in `ide-plugin-roadmap.md`.
- **No forced-state API.** With no persistence, the library cannot meaningfully "force" an entity into a state. The host is responsible for placing entities into an initial state through its own model (see §2.2.3).
- **No built-in observability backends.** Transflux exposes listeners a host builds metrics on (§4.10.3) but does not ship with first-party Micrometer / OpenTelemetry integration in 1.0 (see §7.2).

## 2. Architecture

### 2.1 Core Contracts

The contracts in this section govern how Transflux interacts with the host application. They are deliberately minimal — the library's value is in orchestrating transitions, not in owning data, scheduling work, or coordinating across processes. These contracts apply equally to both DSLs.

#### 2.1.1 State Ownership

The host application owns the entity and its persistence. Transflux operates on an in-memory entity instance for the duration of a transition. The framework reads the current state via a host-supplied `StateResolver<T>` and applies the new state via a host-supplied `StateApplier<T>` (see §2.2.12).

Steps and operations may freely mutate the entity in-place for business reasons; such mutations are part of the host's domain model and are visible to the host immediately. The framework does not snapshot or roll back entity mutations on failure — recovery is the responsibility of user-defined compensation actions.

The `StateApplier<T>` is invoked **once**, after all post-conditions have passed (see §2.4 step 7). Until that point, the entity's state field (or whatever the resolver derives state from) holds the pre-transition value, even if other fields have been mutated by steps. The applier call is the moment the framework considers the transition committed.

#### 2.1.2 Thread Safety

A `StateMachine<T>` handle (see §2.7) is safe for concurrent use across threads and across entities. The library guarantees only that its own internal data structures are not corrupted under concurrent use, and that snapshot reads, `getGeneration()`, and `replaceDefinition(...)` are coherent without host-side synchronisation.

Concurrent transitions on the **same entity** are the host's responsibility to serialize; the framework does not lock or queue per-entity work. Hosts that need single-writer semantics must enforce them externally (database row locks, application-level mutexes, single-threaded executors, etc.).

**Components are shared, so host-implemented contracts must tolerate concurrent invocation.** A `Step`, `Condition`, `ContextMapper`, `Compensation` or listener reaches the runtime as an instance — supplied directly in the Java DSL, or produced by the factory from a YAML `class:` reference, or resolved from a `bean:` one — and one object normally serves every call site that reaches it; a host-supplied instance may be shared more widely than the framework can see. The framework makes no promise that a given invocation gets an object to itself.

Invocations can overlap in time for two independent reasons: a host driving two transitions concurrently (which this section already permits), and a transition's async actions (§4.5.3), which run on another thread while the host goes on. Implementations must therefore be stateless, or thread-safe about whatever state they keep.

**The entity is not synchronised for async work either.** An async action receives the same entity reference the transition held, and the framework adds no locking around it — the rule above applies. Context is the one thing a host can have isolated automatically, and only by asking (§4.5.3.2).

#### 2.1.3 Reentrancy

Reentrancy is **fail-fast**. Invoking a transition from within a listener, operation, step, or condition on the same `StateMachine<T>` for the same entity throws `TransfluxReentrancyException`. The guard keys on the **handle** (see §2.7), not on the snapshot the in-flight execution is running against: a replacement that installs a new snapshot mid-execution does not lift the guard, because the reentrant call reaches the same handle whichever version answers it. Triggering a transition on a *different* entity from within an executing transition is permitted (provided the host is prepared to handle the implications).

**Async work may not drive the state machine that submitted it, for any entity.** This is a separate and stricter rule, and it is categorical: an async action (§4.5.3) or an async listener (§2.2.10) that calls `transitionTo`, `execute`, `fire`, `processEvent` or `processDataChange` on the machine that submitted it - or the queries `canTransitionTo`, `canFire` and `availableTransitions`, since every one of them goes through `entity(...)` - is rejected with the same `TransfluxReentrancyException`, whether or not the entity is the one the transition ran against. Async work is fire-and-forget, so a transition driven from it would report its outcome to nobody — the result would be discarded and a failure would surface only as a log line. Work that has to drive the machine belongs on the synchronous path, or on an executor the host owns and watches. Other state machines are unaffected: only the one that submitted the work is closed to it. The rule holds whichever thread the work runs on, the calling thread included when the executor refused it.

The guard the two rules use is deliberately not the same mechanism. The reentrancy check above is about one thread's call stack, which is why it permits a different entity; the async-work ban is about work that has left the transition's timeline entirely, which is why it does not.

#### 2.1.4 TransitionResult

Direct transition execution (via `transitionTo(...)`, `execute(...)` and `fire(...)`) returns a `TransitionResult<T>` describing the execution outcome. The host-driven trigger entry points `processEvent(...)` and `processDataChange(...)` instead return a `ProcessResult<T>`, because they may match no trigger at all and fire nothing: `ProcessResult` exposes `fired()` (whether any trigger matched), `firedTriggerId()` (the matched trigger, an `Optional<String>`), and `result()` (an `Optional<TransitionResult<T>>` carrying the fired transition's outcome). `fired() == true` does **not** imply success — a matched trigger can fire a transition that then fails. The `TransitionResult<T>` carried inside a fired `ProcessResult` (and returned directly by the other entry points) describes the execution outcome:

`TransitionResult` is a record, as the listener payloads are:

- `boolean success()` — terminal outcome; `failure()` is its negation.
- `String sourceStateId()`, `targetStateId()`, `transitionId()` — the transition that was attempted, its source being the state it left. The target is the transition's declared target whatever the outcome; on a failure the entity is still in the source state, since the applier never ran.
- `T entity()` — the entity the transition ran against.
- `String executionId()` — the id of this execution, the one everything the execution reached saw on its `Transition` (§2.2.4). It is drawn before the pre-conditions run, so a rejected result carries one too.
- `Throwable error()` — present iff `success()` is `false`.
- `List<ActionPath> executedPath()` — ordered list of executed actions, in invocation order. Every action is recorded, whichever form it was authored in, and it is recorded **before** it runs: an action that throws still appears on the list, since it did execute, and its entry precedes any sub-entries it produced. Nested entries are reported as **qualified paths** (`parent-id/child-id`, recursively for deeper nesting); top-level entries appear under their bare id. See §4.5.2 for nesting semantics.
- `List<ActionPath> compensatedPath()` — ordered list of compensations that ran (empty on success), in the LIFO order they unwound. Any action may declare a compensation, so this list carries the same kind of entries as `executedPath()` and uses the same qualified-path encoding. A compensation is on it once it was invoked, whether or not it returned.
- `List<CompensationFailure> compensationFailures()` — the compensations among those which threw, in the same order, each a `CompensationFailure(ActionPath path, Throwable error)`; empty when every one returned. An action listed here may not have been rolled back, so a host reading `compensatedPath()` as "undone" checks this list too (§2.2.11).
- Timing metadata: `startedAt()`, `completedAt()`, `duration()`. Per-action durations are not on the result; an action listener receives each one on its payload (§2.2.10).

Business outcomes (failed conditions, failed actions, post-condition violations) are reported through `TransitionResult` rather than thrown. The one exception is a `java.lang.Error`, which is rolled back and rethrown rather than reported (§2.2.11). **Configuration and validation errors** — invalid definitions, missing transitions, unknown states, illegal builder usage — throw `TransfluxValidationException` synchronously.

**What the framework itself refuses mid-transition has its own type**, `TransfluxExecutionException`, so that a result's error — and a compensation route (§2.2.11) — can tell "the framework rejected this" from "the definition is broken" and from "host code threw". It has four subtypes, each carrying the ids a host would otherwise parse out of a message: `TransfluxConditionException` (`getConditionId()`, `getRole()` — `PRE_CONDITION` or `POST_CONDITION` — and `getTransitionId()`; a pre-condition that throws an exception is reported as one too, with the exception as its cause), `TransfluxNoMatchException` (`getChoicePath()` — the choice's qualified path, as on the executed path — and `getChoiceId()`, its leaf, for a choice declared `withNoMatchBehavior(ERROR)`), `TransfluxIterationLimitException` (`getActionPath()` and `getLimit()`, for a loop whose condition still holds once its iteration limit has run, §2.2.5.2), and `TransfluxContextException` (`getSubjectId()` — the action, or the listener for an async notification whose context would not fork — for a context crossing only runtime can check: a call-site mapper producing `null` or the wrong type, a `ForkableContext` forking to `null`). None of them extends `TransfluxValidationException`. A context crossing that fails for async work happens after the commit and reaches no result: the async action is not started, or the notification is lost, with a warning.

#### 2.1.5 Action Result Mapping

`Step<T, C>.execute(entity, context, transition)` returns `void`. Any data an action produces flows back to the caller through the user-provided context (which the host populated before invocation and reads after the transition completes). `TransitionResult<T>` carries only execution metadata, not domain output. `Step<T, C>` is a pure functional contract — identity lives on its corresponding def (see §2.2.5).

#### 2.1.6 Action Entity-Awareness

Actions are entity-aware. Every action receives `(entity, context, transition)`. An action may mutate the entity, derive data from it, read from the context, and write results back to the context. Actions are reusable: the same class or instance can be registered under multiple ids and referenced from multiple call sites, and they are not entity-agnostic context manipulators. `Step<T, C>` carries no identity of its own — ids are declared at the registration or declaration site, not on the class.

This shapes the compensation contract too (see §2.2.11): a unified `Compensation<T, C>` interface receives `(entity, context, failure)`, and any action may declare one.

### 2.2 Core Components

#### 2.2.1 Component Identification

All components in Transflux (states, transitions, actions, conditions, triggers, and others) carry a stable identifier so they can be referenced, looked up, and reported in diagnostics. The identifier lives on the **definition** — the configuration object that declares how the component behaves (e.g., `StateDef`, `TransitionDef`, `StepDef`, `OperationDef`, the `step(id, ...)` and `condition(id, ...)` registrations on `StateMachineDef`, plus a condition declared in place). The runtime executables themselves (`Step<T, C>`, `Condition<T, C>`) are pure functional contracts and do **not** carry identity — the same class can be registered any number of times under different ids. At runtime the framework carries internal **bound records** (`BoundAction`, `BoundCondition`) that pair the pure executable with the framework-owned id; diagnostics and `executedPath` / `compensatedPath` pull from the bound side.

**Component ID:**
- **Required property** on every component definition.
- Must be unique within its namespace. States, transitions, triggers and registered listeners each have a state-machine-wide namespace of their own; registered actions (in every authoring form) and registered conditions share one. An action, a condition or a listener declared in place claims no id there: nothing references it, so an action's id is a segment of its qualified path and unique only among the declarations sharing its parent (§4.5.2.5), a condition's or a listener's is unique only within its list, and each may equal a registered id.
- Used for internal referencing, component lookup, and programmatic access.
- Opaque strings; the library does not mandate a casing convention. Examples in this document use **kebab-case** for readability.

**No names or descriptions.** A component carries its id and nothing else that describes it, in either DSL. A Java definition is documented with comments, a YAML document with `#` comments. A display name can be added later without breaking anything; removing one after 1.0 could not.

**Example:**
<!-- corpus: identification -->
```yaml
states:
  - id: trial
  - id: active
```

There is one narrow exception: **expression conditions declared in place** are not required to specify an `id`. One that omits it is named by its text, which is what a log line and a failed condition report. It takes part in no id check, so the same expression may appear twice in one list: the two are one condition written twice. Every other form — a reference, an instance, a predicate, and YAML's `class:` and `bean:` — must declare an `id` explicitly.

#### 2.2.2 StateMachine

The central orchestrator that manages entity state transitions and coordinates all framework operations.

**Responsibilities:**
- Maintain the state transition matrix definition.
- Validate transition requests against defined rules.
- Execute transition operations and manage their lifecycle.
- Handle trigger evaluation and activation.
- Coordinate pre/post-conditions and listeners.
- Manage operation contexts and data flow.
- Invoke the configured `StateApplier<T>` to commit successful transitions.

**Metadata.** A state machine carries an optional id and version, set on the definition and reported by the built `StateMachine` (`null` where none was given). The version is an opaque string the framework never parses or compares; it is there for a host that loads definitions from an external source (§2.6) and needs to know which one a machine is running. Both belong to the definition rather than to the handle: after a replacement (§2.7) the machine reports the new definition's, and replacing does not compare ids — the entity type is the handle's only identity contract. The framework logs id and version when a definition is built and when one is swapped in.

#### 2.2.3 State

Represents individual states in the state machine and their behavior.

States are characterized by their transition patterns rather than explicit types:
- **Initial states** have no incoming transitions and serve as entry points where entities begin their lifecycle.
- **Terminal states** have no outgoing transitions and represent final states in the entity lifecycle.
- All other states can have both incoming and outgoing transitions.

The host is responsible for placing entities into an initial state through its own model. The library trusts whatever value the configured `StateResolver<T>` returns; it does not provide an API to force an entity into an arbitrary state (this is a 1.0 non-goal — see §1.3).

**Properties:**
- State identifier.
- Optional entry/exit listeners (see §2.2.10).

A state does not own its transitions: a transition names the states it leaves and enters (§2.2.4).

#### 2.2.4 Transition

Defines valid state changes and their associated operations, conditions, and triggers.

**Components:**
- Source and target states, both of which must be declared states; a transition naming an undeclared one fails the build. A transition is declared on the state machine, beside the states, rather than inside its source state, so a definition reads as a list of states and a list of edges in both DSLs.
- A transition may leave several states. It stays one transition - one id, one body, one set of conditions, triggers and listeners - and an execution reports the state it actually left as its source, on the `Transition` its conditions and listeners receive and on `TransitionResult`. "Cancel" is the typical case: one piece of work, one target, several states it may start from.
- A body: an ordered list of actions (optional, §2.2.5.1).
- Pre-conditions (must be met **before** execution).
- Post-conditions (must be met **after** execution; violation triggers rollback / compensation).
- Triggers (manual, event-based, data-based).
- Transition-specific listeners (`onStart`, `onComplete`, `onError`, `onRejected`).

A transition declares no compensation of its own; rollback belongs to the actions in its body (§2.2.11).

**One runtime view.** `Transition` is the read-only view: the transition's id, source state - the one this execution left - target state, and the execution's id, carrying nothing that can run work or change anything. It carries no context type. Every piece of host code an execution reaches receives it: a step's body, pre- and post-conditions, a branch condition, a loop condition, all three listener categories, and the transition's async actions. None of them can run another action — what runs, and in what order, is declared in the definition (§2.2.6).

**One id per execution.** Each execution - every call of `transitionTo`, `execute` or `fire`, and every trigger `processEvent` or `processDataChange` fires - draws an id before its pre-conditions run, and hands one `Transition` carrying it to everything it reaches, so a listener's record, a step's log line and the returned `TransitionResult` can be joined on it. Views of one transition from two executions are therefore not equal; a host tells transitions apart by `getId()`. A transition's async actions and async listener notifications carry the id of the execution that submitted them. A view belonging to no execution reports none (`null`): what a data trigger's gate receives, since it runs before the trigger is selected, and what a pre-condition receives under a query (`canFire`, `canTransitionTo`, `canExecute`, `availableTransitions`). The id comes from `withExecutionIdFactory(Supplier<String>)` on `StateMachineDef`, called once per execution on the calling thread - so a host returns its own request or trace id from there - and is a random UUID (`UUID.randomUUID()`) without one. The factory belongs to the definition: a replacement which declares none (§2.7) draws random ids. It is called once the reentrancy guard (§2.1.3) has admitted the call, so a reentrant call is refused before host code runs. A factory which throws an exception, or returns `null` or a blank id, fails the call with a `TransfluxValidationException` before anything runs; an `Error` propagates, as everywhere else. YAML has no spelling for it, as for `withAsyncExecutor(...)`: a document cannot supply a function.

#### 2.2.5 Action

The unit of work executed during state transitions: a step, an operation or a choice. The one form a host implements is a step's body, `Step<T, C>`, a **pure functional contract** with a single `execute(entity, context, transition)` method plus an optional `getCompensation(entity, context)`; it is identity-free at runtime, and the definition side carries the id. The third parameter is the read-only `Transition` of §2.2.4.

**Three authoring forms, mutually exclusive:**
- **`StepDef`** — *imperative*: a Java body, supplied as a `Step<T, C>` instance. It is a leaf: it binds no children and runs no other action. Parallelism it needs it does itself, in Java, returning once the work is done.
- **`OperationDef`** — *declarative*: an ordered list of members, where declaration order **is** execution order. There is no Java body; at build time the framework synthesizes the executable that walks the members.
- **`ChoiceDef`** — *declarative*: branches whose conditions are evaluated in declaration order, the first that holds running its members. Like an operation, it has no Java body.

**Vocabulary:** a *step* is an imperative action, an *operation* is a declarative one, and a *choice* is a declarative one that runs the first of its branches whose condition holds. The distinction is what the author wrote, not what the runtime does — every form executes through one path (§2.4) and is dispatched identically. The authored form travels with the action as an `ActionKind` and surfaces in diagnostics so a message can name the thing the way its author wrote it.

**A transition's body is an ordered list of actions**, in any of the three forms and in any mix — the same member grammar a declarative container and a choice's branch carry (§2.2.5.1). There is no elevation mechanism and no need for a single-member wrapper, and no wrapper either when a transition does several things: the members sit directly on it, in the order written. What the transition carries beyond that list — states, conditions, triggers, the commit — is around the list rather than in it, so the transition is not itself an action: it holds no id in the action namespace, no compensation of its own and no action listeners. Rolling the body back as a unit is a matter of declaring it as one.

**Features:**
- Type safety (entity, context) with generics.
- Synchronous execution; work nothing waits for is a transition's async actions (§4.5.3).
- Error handling and compensation strategies.
- Granular control through nesting: an operation or a choice contains other actions, recursively.
- Repetition: any action may loop while a condition holds (§2.2.5.2).

`Step.execute` returns `void`; results flow through the context (see §2.1.5).

##### 2.2.5.1 The Member Grammar

Five things hold an ordered list of actions: a declarative container, a choice's branch, its default branch, a transition's body and a transition's async actions (§4.5.3). Every one admits the same ways of filling a position — reference an action by id, optionally through a call-site mapper (§4.5.2), or declare one in place as a step, an operation or a choice. In Java that invariant is one self-typed interface, `ActionSequence<T, C, SELF>`, which the five def types extend, so each member form is declared exactly once and a chain keeps the concrete type it started on; it is also the type a generic caller walking a member list is written against. Whether anything waits for a member is a property of the list it sits in, never of the member: every list runs synchronously except a transition's async actions.

What differs between the five is what the enclosing thing *is*, not what a member may be. A container is also an action, so it carries an id, a context type, compensation, listeners and a loop. A transition carries its states, conditions, triggers and the state commit, and is not an action at all; its async actions carry nothing beyond their members. **A branch is not an operation**: it has a condition, belongs to its choice, is not independently referenceable, and is not an action — so it shares the member grammar without sharing the contract, which is why a branch has no compensation of its own and no id in the action namespace.

##### 2.2.5.2 Loops

An action of any form may repeat: its definition declares a loop condition, and the action runs again for as long as the condition holds. A loop is a property of the action rather than a form of its own, so it adds no member verb and no position, and only a definition carries one — a step declared in place from a bare instance has none.

- **The condition is checked before each iteration**, so an action may run zero times. Such a loop still records its path on `executedPath`, once, so the reported tree shows it was reached; nothing ran, so no listener is notified and no compensation is captured.
- **The condition takes any condition form** (§2.2.9) and reads what the action receives: the enclosing context for an action declared in place, its own context for a registered one.
- **The context is produced once for the whole loop.** Pass-through hands it over as it is; a call-site mapping (§4.5.2) builds it before the first check and writes it back once, after the loop ends normally. The condition and every iteration therefore see one object, which is what lets a counter or a cursor in it advance: "run N times" is a condition over a counter in the context, and a `forEach` is a cursor there.
- **Each iteration is a full invocation** (§2.4 step 5): its compensation is captured, its listeners notified and its path recorded every time. A path therefore repeats on `executedPath` and `compensatedPath` once per iteration — `ActionPath` carries no iteration index — and after a failure every iteration's entries drain in LIFO order.
- **An iteration limit is an optional guard, not a count.** When the condition still holds after the last permitted iteration, the transition fails with `TransfluxIterationLimitException` (§2.1.4), carrying the action's path and the limit, so a runaway loop stops with its work reported as unfinished rather than silently. A limit on an action with no loop condition fails the build.
- **The loop belongs to the call that reaches the action.** A failure of the loop itself — its limit, or a condition that throws — is a failure of the enclosing action: every iteration that ran completed, so the looping action's own error listeners are not notified, while its parent's are, and a compensation route on the parent tells the limit apart by type.
- **A loop does not catch a failure**: an iteration that throws fails the transition at once. A retry is a step which handles its own exceptions and repeats while it has not succeeded, the limit doing the failing (§4.4.4).

#### 2.2.6 Action Invocation

An action is invoked in one way: as a member of an ordered list — a transition's body or its async actions, a declarative container, or a choice's branch — declared there or referenced by id. Every invocation flows through the same internal path, so id recording, timing, nesting, and compensation registration are uniform wherever the member sits.

**A Java body does not dispatch.** Orchestration is declarative only — a sequence, a choice, a loop (§2.2.5.2) — so the build sees every action a transition can reach. Work that loops over actions or fans out, and cannot be written that way, is one step which calls Java services directly and has one compensation.

A reference names a callee and nothing more. Which form the callee was authored in is a property of *its* registration rather than of the call, which is why there is a single `run(...)` verb at every reference position instead of one per form. The `step(...)` and `operation(...)` verbs appear only where an action is being *declared*, because there the form is being chosen at that site.

#### 2.2.7 Context

Manages shared state during transition execution.

**Responsibilities:**
- Shared data storage during operation execution.
- Type-safe data access and manipulation.
- The host populates the context before invocation; the host reads results after the transition completes.

Context access from async work is governed by the rules in §4.5.3.2 — by default an async action shares the transition's context reference with the host; isolation is opt-in, either by implementing `ForkableContext` or by mapping at the async action's call site.

**Null context for Object-typed components from Void callers.** A transition declared with `Void.class` context (see §4.5.2.8) rejects any non-null firing value at the dispatch boundary. A member inside that transition may still pass through to an `Object.class`-typed reusable component — the build-time pass-through check admits this unconditionally, since `Object.class` components are by definition context-agnostic. At runtime, the component's context parameter receives `null`. Component bodies registered under `Object.class` are expected to tolerate a `null` context; the canonical reason to register under `Object.class` is "this component ignores the context," which the null-tolerance follows from.

#### 2.2.8 Trigger System

Manages the various mechanisms for initiating state transitions.

**Trigger Types:**

- **ManualTrigger** — names an explicit invocation point. A manual trigger is more than syntactic noise: it provides a handle that carries trigger-specific pre-conditions, which may differ from the transition's defaults. Useful for cases like "cancellation cron" — the cron itself runs in the host's scheduler, but the in-library `cancellation-cron` handle anchors its pre-conditions. Reacting to a specific trigger does not require binding listeners to it: a transition listener reads the firing trigger off its payload (see §2.2.10). There is no trigger catalog: a host fires the ids its own code knows, since firing needs a meaning and a context only it supplies, and asks `canFire` (§4.9.1) which of them may fire now.

- **EventTrigger** — transitions initiated by host-published events. The host pushes events into the state machine via `processEvent(eventId, eventData)`; the framework matches them against the triggers leaving the entity's current state, and the first whose filter passes fires.

- **DataTrigger** — transitions initiated by the host calling `entity(e).processDataChange()`. The framework re-evaluates the data triggers on transitions leaving the entity's current state, in declaration order, and fires the first whose gate holds. The gate runs before any context exists, so it is a condition against none. **Transflux does not watch entity fields, hook into ORM change tracking, or run background evaluations** — data triggers are host-driven re-evaluation only in 1.0. Background watching is a Post-1.0 theme (see §7.2).

**An event or data trigger builds the context of the transition it fires.** Whoever selects the transition supplies its context: `transitionTo`, `execute` and `fire` name the transition, so the host passes the context; `processEvent` and `processDataChange` let the framework select one - the first trigger whose filter passes, or whose gate holds - so that trigger's mapping builds the context, from the entity and the event payload for an event trigger and from the entity alone for a data trigger, on the calling thread, once the filter or gate has passed. A filter therefore sees the entity and the event, and a gate the entity, neither a context. A transition declaring a context other than `Object` or `Void` requires each event or data trigger on it to declare a mapping, a `Void` one refuses one, and on `Object` it is optional, the transition running with `null` without one; the build checks all three. What a mapping produces is checked as a call-site mapping's is (§4.5.2): `null` or a wrong type for a transition that declared a context other than `Object` is a `TransfluxContextException` naming the trigger, thrown from the entry point with nothing started, and a mapping that throws is reported naming the trigger, as a filter or a gate that throws is. The scan does not move on to the next trigger - the trigger was selected, and a broken mapping is a failure to report, not a reason to fire something else. Data that is neither on the entity nor in the event comes from a service the mapping calls, or rides in the event's payload, which is the host's own object.

**A trigger is declared on a transition or registered once and attached to several.** A registration on the state-machine definition claims the trigger's id and carries everything the trigger is — its kind, a manual trigger's pre-conditions, an event trigger's event and filter, a data trigger's gate, and the context type it was declared against; a transition then attaches it by id, and the build checks that context against each transition it is attached to. A manual trigger runs against the context the host hands the transition, so its registration's context must accept the transition's; an event or data trigger builds that context, so where the transition declares one, its registration must be declared for it or a subtype of it. It stays **one trigger**: a transition listener's payload names it as the origin whichever of them ran — the payload carries the transition beside it. Firing a shared manual trigger selects the attachment leaving the entity's current state, so a host fires `manual-cancel` without knowing whether the entity is `active` or `suspended`; two attachments of one manual trigger leaving the same state would make that choice ambiguous and fail the build, counting every state a transition leaves. Registering a trigger nothing attaches is not an error — a component library may register what a given definition does not use, and firing it reports that it leaves no state. Within one transition, dispatch scans the triggers it declared in place before the ones it attaches, and a transition may not attach the same trigger twice. The same holds for an event or data trigger: its filter or gate is one object, evaluated identically at both attachments, so neither can choose between them. What stays legal is two *different* triggers leaving one state, which is what first-match in declaration order decides. A trigger declared in place on a transition claims its id state-machine-wide all the same, since a host fires it by that id, and is visible to that transition alone: nothing else can attach it, and sharing one means registering it.

#### 2.2.9 Condition System

Provides validation and gating mechanisms for transitions. `Condition<T, C>` is a **pure functional contract** with a single `test(entity, context, transition)` method, whose third parameter is the read-only `Transition` of §2.2.4: deciding whether work runs is not doing work, and the parameter is there so that one condition registered under a single id can tell apart the transitions it is attached to. Condition ids live on the def-side authoring vocabulary — the `condition(id, ...)` registrations on `StateMachineDef`, and the in-place declarations at every attachment site: a transition's pre- and post-conditions, a manual trigger's pre-conditions, a branch, an action's loop, and a data trigger's gate.

**Types:**
- **PreCondition** — validates transition eligibility before execution.
- **PostCondition** — validates successful transition completion. If a post-condition is not met, the transition is rolled back and registered compensation actions are executed.
- **Loop condition** — decides, before each iteration, whether a looping action runs again (§2.2.5.2).

A condition's authoring shape — a reference, a condition object (a `Condition`, a `BiPredicate` or a `Predicate`), or an expression — is defined uniformly by the **Condition Descriptor** grammar (see §3.6.1 and §4.7). The Java DSL takes the object directly; YAML names its class under `class:`, which the factory resolves into the object, or a bean under `bean:`, which the bean resolver hands out (§3.1.5).

#### 2.2.10 Listener System

Enables observation and reaction to state machine events.

**Listener Types:**
- **State entry/exit listeners** — fire when an entity enters or exits a particular state.
- **Transition start/complete/error/rejected listeners** — fire when a transition starts, when it completes successfully, when it fails, and when a pre-condition rejects it.
- **Action start/complete/error listeners** — fire when an individual action starts, returns, and throws, at every nesting depth.

Both DSLs support all three listener categories symmetrically.

The three categories differ in what they can tell the host. A state listener answers "this entity reached this state"; a transition listener answers "this unit of work ran, and here is its outcome"; an action listener answers what happened *inside* that unit of work — which actions ran, in what order, under which context, and which one threw. The last is the capture a metrics collector cannot give: counters and timings answer "how often" and "how long", not "what did this particular invocation see". Recording individual payloads when they match a condition — "where does this null come from?", "how does this user reach this end state?" — is what action listeners exist for.

**Listeners observe; they do not gate.** An exception thrown by a listener is caught and logged; it does not fail the transition, does not trigger compensation, does not suppress the listeners registered after it, and does not appear in the `TransitionResult`. This holds at every hook, and it is deliberate: no hook is positioned where failing the transition would be honest. The start hook runs before any step could have been compensated; the complete, exit and entry hooks run after the `StateApplier` has already committed; the transition's error hook runs after compensation is finished; its rejected hook runs once the pre-condition's verdict is in, with nothing having run. The action hooks are the one position that sits in the middle of a live execution, which makes the rule stricter rather than weaker there: failing on an observer's behalf would compensate work the transition itself had no complaint about. Rejecting a transition is a pre-condition's job (§2.2.9).

**Registration and ordering.** A listener attaches either to a single owner — a state, through `onEntry` / `onExit`; a transition or an action, through `onStart` / `onComplete` / `onError`, and a transition through `onRejected` too — or to every owner of that kind, through the `onAnyStateEntry` / `onAnyStateExit` / `onAnyTransitionStart` / `onAnyTransitionComplete` / `onAnyTransitionError` / `onAnyTransitionRejected` / `onAnyActionStart` / `onAnyActionComplete` / `onAnyActionError` registrations on the state-machine definition. At each hook the owner's own listeners run first, in declaration order, followed by the global ones, also in declaration order. Every listener carries a required id per §2.2.1; registered listeners share one namespace across all three categories, and one declared in place is unique only among its hook's entries.

**The id names the listener, not the attachment.** A listener is either declared in place at a hook or registered once on the state-machine definition — under its category, with the context type it was written against — and attached by id wherever it is wanted. Attaching claims nothing, so one registered listener sits on any number of owners and hooks, and everything declared on it, `withAsync` included, holds at every one of them. It is not additive either: a hook holds one id once, so attaching a listener twice at one hook, or beside a declaration of the same id, is refused where the second is written rather than notifying twice. The build checks a registration's context type against each owner it is attached to. A registration spanning every transition or every action — attached at one of the state-machine-wide hooks — takes `Object`, and one declared against a narrower context is refused there rather than at whichever owner it would first break on. The same listener may be attached to an owner and at a state-machine-wide hook at once, and is then notified at both. A listener declared in place is referenced by nothing, as an action or a condition declared in place is (§2.2.1): no hook reaches it by id, its owner's other hooks included. A listener serving several hooks is therefore registered, or declared at each of them — the same instance in Java, which is a listener per hook, each with its own `withAsync`.

**An action listener attaches to the action, not to the call site.** It is declared on the action's own definition and fires at every invocation of that action — as a member of a transition's body, as a container member, and as a choice's branch member, declared in place or referenced by id. Which observers an action has is a property of the action, exactly as its compensation is; a by-id reference therefore carries no listener attachment of its own, and needs none. A transition's body is not itself an action (§2.2.5.1), so nothing notifies for it: the first action notification of a transition is its first member's, and there is no root node above that to observe.

**Complete and error partition the outcomes.** Exactly one of them follows every start notification, and neither occurs without one. This holds for transitions and for actions alike. A completion listener therefore never has to check whether the transition actually worked, because a failure reaches the error hook instead. For actions the error hook fires at *every* enclosing level as the failure propagates outwards, each reporting the same throwable: a container whose member threw did fail, and the whole subtree failed with it.

**A rejection stands alone.** A transition whose pre-condition - its own, or the firing trigger's - rejects it or throws never reached the start hook, which §2.4 places after the pre-conditions, so it notifies the rejected hook and nothing else. Every execution that returns a result, or rethrows an `Error` short of a `VirtualMachineError`, therefore notifies one of two shapes: a start followed by its outcome, or a rejection. The payload's result carries a `TransfluxConditionException` naming the condition either way; when the condition threw, what it threw is the exception's cause, which is how a listener tells a broken condition from a refusal. A query (§4.9.1) evaluates the same pre-conditions and notifies nothing, the rejected hook included, and so does an entry point that throws rather than running a pre-condition - an unknown id, a context the transition refuses, a trigger's mapping that fails.

**Transition listeners receive the outcome and the origin.** At every hook but the start the payload carries the same `TransitionResult` the caller receives, so a listener sees the executed path, the compensated path, the error, and the timings without the host having to thread them through. The payload also names the trigger that caused the execution, or reports none when the host invoked the transition directly — that is how a listener reacts to one invocation path (`cancellation-cron` but not `manual-cancel`) without listeners being bound to triggers individually.

**An action listener's outcome carries a duration.** At its complete and error hooks the payload reports how long the action's body ran — measured around the body alone, so the action's own start listeners are not counted in it, and computed before notification, so it is right for an async listener too. The start hook carries none.

**An action listener receives the action's own context.** Where the call site maps the context (§4.5.2), the listener sees the mapped child context — the very object the action's body is handed — not the enclosing transition's. Its payload also carries the qualified path of the invocation, which is the same value that invocation contributes to `executedPath`, so a listener can line its record up against the reported tree without reconstructing the nesting; and the form the action was authored in, which is how a listener filtering noise tells a declarative container from an imperative leaf.

**Context typing splits the categories.** A transition declares exactly one context type, and so does an action, so a listener attached to either receives that type directly. A state does not: it can be entered from transitions carrying different context types, so a state listener takes the firing context as `Object` (possibly `null`). Registrations that span every transition, or every action, are the same case and likewise take `Object`. The rule of thumb: needing a typed context means writing a transition or action listener; needing only to know that an entity entered or left a state means writing a state listener, which is then free to treat whatever context it is handed generically — serialising it into an audit trail, for instance.

**The transition handed to a listener is read-only.** A listener's payload carries the responsible transition as the read-only `Transition` of §2.2.4 — its id, source, target and execution id — the view every piece of host code an execution reaches receives. Every hook of one execution, in all three categories, carries the same execution id, which is how a listener joins the records of one run.

**A listener may run asynchronously.** Declaring `withAsync()` on a listener's def hands each of its notifications to the state machine's executor at the hook rather than invoking it there, so the transition does not wait for it. It is the same executor a transition's async actions use (§3.8), and a definition declaring an async listener builds one. Everything above still holds — the listener observes, and whatever it throws is logged and swallowed, now on whichever thread ran it — and four things change.

- *No ordering.* Notifications are submitted in declaration order, interleaved with the synchronous listeners at the same hook, but run whenever the pool runs them: an async `onComplete` may be handled before the same transition's `onStart`. A listener that needs order stays synchronous.
- *Its own context where the context allows it.* A context implementing `ForkableContext` is forked on the notifying thread, once per async listener per notification; any other context is shared, as with an async action that does not map (§4.5.3.2). The entity is always shared. A `fork()` that throws or returns `null` loses that one notification with a warning; it cannot fail the transition, because a listener never gates.
- *It may not drive the machine.* An async listener runs under the same ban as an async action (§2.1.3): it may not start a transition on the state machine that notified it, for any entity — stricter than a synchronous listener, which may drive a different entity — because what it started would report to nobody.
- *A refused submission runs on the notifying thread.* When the executor refuses a notification — a full queue, or a state machine that has been closed — it is handled where it was notified, under the same ban, and nothing is lost; saturation shows as back-pressure on the thread that notified — the transition's, or the pool worker running a transition's async actions (§4.5.3). There is no policy to choose: as for a transition's async actions (§4.5.3.1), a refusal is one the executor signals by throwing. An executor that fails in any other way loses that one notification with a warning, and fails nothing.

Volume is set by the hooks rather than by the listener count, and the categories differ by orders of magnitude. A transition notifies its start, its outcome, its source state's exit and its target state's entry — at most four submissions for a listener attached to all of them. An action notifies twice per *invocation*, at every nesting depth: a global async action listener submits twice for every action a transition runs, and an operation of a thousand members submits two thousand notifications from one transition. That fills the default queue, after which the overflow runs on the thread that notified and slows it down. A high-volume action listener belongs on the synchronous path, or on a pool sized for it.

**A global listener reaches every owner of its category; no owner turns it off.** Global listeners are the host's to register, so what they record is the host's decision - the shipped trace leaves the context out unless asked (§3.8) - and an owner that wants an observation of its own attaches its own listener.

#### 2.2.11 Compensation Engine

Manages error recovery and rollback operations.

**Features:**
- Stack-based compensation execution (LIFO).
- **A single `Compensation<T, C>` interface**, receiving `(entity, context, failure)`. **Any action may declare one**, in any of the three authoring forms.
- **Exception-specific routing** — an action may declare a different rollback for each kind of failure it expects, and the framework selects among them once the failure is known.
- The compensation is captured **before** the action runs and pushed onto the rollback stack at that point, so an action that throws partway through producing side effects still has its rollback registered (§2.4 step 5). What is pushed is the action's whole routing table, since which entry of it applies depends on a failure that has not happened yet.

There are three authoring channels. An imperative action can return its compensation dynamically from `getCompensation(entity, context)`, which sees the same entity and context references `execute` will run against. Any action's *definition* can declare one statically through `withCompensation(...)` — the only channel open to a declarative container, which has no Java object to hang the dynamic hook on. And any action's definition can declare **routes** through `forException(type, compensation)`, each answering for one kind of failure. Every compensation receives the failure being rolled back beside the entity and the context - the one that ended the transition, or the async action - so one that has to tell failures of a type apart branches on it.

**Exactly one compensation runs for one invocation of an action** — a loop's iterations are an invocation each (§2.2.5.2) — and it is the first of those three that answers for the failure at hand: a matching route, then the declared fallback, then the dynamic hook. Two consequences follow from that order. A declared fallback suppresses the dynamic hook entirely, because it answers every failure anyway and consulting both would put one invocation on `compensatedPath` twice; routes alone do *not* suppress it, because a route that misses has said nothing about this failure and does not get to veto on the action's behalf. And when nothing answers at all, the action is simply not rolled back and does not appear on `compensatedPath` — that list reports what actually ran, not what was eligible to.

**Routing rules.** A route answers when the failure is an instance of its declared exception type, subclasses included. Routes are tried in declaration order and the first match wins — the rule a Java `catch` chain follows. A route declared after one for the same type or a supertype could therefore never match, and declaring it is refused, as javac refuses the unreachable `catch`; so is a fallback beside a route for `Throwable`, which leaves it nothing to answer. Note that the failure a route is matched against is **the one that ended the transition**: the same throwable for every entry on the rollback stack, not necessarily one this action threw, since most of what unwinds never threw anything at all.

**A `java.lang.Error` rolls back too, and is then rethrown.** An `AssertionError` or a `LinkageError` is raised on a perfectly healthy JVM, and leaving the side effects of completed actions in place because of one is a worse outcome than running their compensations. So an `Error` drains the stack and notifies the error hooks exactly as an exception does — routes match it like any other failure, and one a pre-condition throws notifies the rejected hooks — but it is never converted into a `TransitionResult`: once the rollback is done it propagates to the caller. One case is exempt. A `VirtualMachineError` (out of memory, an internal error) propagates at once with no rollback and no notification, because driving rollback handlers through network calls on a JVM that can no longer be trusted is more dangerous than abandoning them; a route declared for one is rejected at definition time, since it could never match. Wherever the framework *contains* a failure rather than acting on it — a listener, a compensation that throws mid-drain, a transition's async action, which runs once nothing is left to rethrow to (§4.5.3.1) — an `Error` is contained exactly as an exception is, with the same warning: an observer's `AssertionError` fails nothing, and one thrown by a compensation does not cost the entries beneath it their rollback. Only a `VirtualMachineError` escapes those seams.

**A compensation that throws is reported, not retried.** The drain logs it at WARN and goes on to the entries beneath it. During a transition's drain it is also recorded on `TransitionResult.compensationFailures()` under its action's path, the action staying on `compensatedPath()`, since its compensation was invoked; the result reaches the caller and the error listeners alike, so an `Error`-ended transition's failures still reach the error hook before the `Error` is rethrown. An async action's drain has no result to report to, and the warning is all it leaves.

At rollback each compensation receives **the context its action ran against** — the mapped child context where the call site mapped one (§4.5.2), not the enclosing transition's. That is what makes the compensation's contract, "the same references `execute` saw", hold at a mapped call site.

**A transition declares no compensation of its own.** A compensation belongs to an action: it is pushed under that action's qualified path and reported under it on `compensatedPath`, and a transition's body is a member list, not an action — it has no path to report under, and transition ids live in a different namespace from action ids. "Undo whatever this transition did, last" is one wrapping `operation` carrying the compensation, which brings a real id and a real path with it.

Container compensation is **additive, not a replacement**: a container's own compensation and its members' all run. Because the container is pushed on entry, before it dispatches anything, LIFO unwinding drains its members first and the container last. One consequence is worth stating plainly, since it reads like a bug in a stack trace otherwise: a container's compensation runs even when its first member fails immediately, before the container itself did anything of its own.

#### 2.2.12 State Resolver and State Applier

The host wires two paired components into the state machine.

**`StateResolver<T>`** determines the current state of an entity. Because state can be a *computed* property (e.g., a contract may report "created" until its start date, then "started"), the resolver is a function — not necessarily a simple field accessor. Resolution approaches:

- **Lambda function**, which is the idiomatic form: `e -> e.getStatus().name()`.
- **Dedicated class** implementing `StateResolver<T>`, supplied as an instance.

**`StateApplier<T>`** finalizes a successful transition by writing the new state to the entity. The applier is invoked **once**, after all post-conditions have passed (see §2.1.1). Application approaches mirror the resolver:

- **Lambda function**: `(e, s) -> e.setStatus(MyState.valueOf(s))`.
- **Dedicated class** implementing `StateApplier<T>`, supplied as an instance.

Both are host-supplied bridges and the Java DSL ships no sugar around either — no class-name form and no SpEL property path. The YAML DSL, which has no lambda to write, accepts a class name or a SpEL expression for each (§3.2.1). Where the entity's state is an enum, the two lambdas above are the canonical pairing, and they are honest about where the bidirectional binding lives.

**Key Characteristics:**
- The resolver/applier pair is a property of the state machine itself, not of individual transitions or triggers.
- The resolver runs before transition eligibility checks; the applier runs immediately before `onComplete` listeners.
- Type-safe in Java; SpEL-typed in YAML.
- In the simplest case the resolver reads `entity.status` and the applier writes `entity.status`. In more complex cases, the resolver computes state from multiple fields while the applier still writes a single "current state" field that the resolver then prefers over its computed fallback. The library does not mandate any particular pairing.

### 2.3 Component Relationships

```
StateMachine
├── StateResolver + StateApplier (instance or lambda; class or SpEL in YAML)
├── Global Listeners (state, transition, action)
├── States
│   └── Entry/Exit Listeners
├── Transitions (one or more source states, one target)
│   ├── Body: ordered Actions (step, operation, choice; run or declared in place)
│   │   ├── Nested Actions
│   │   ├── Context
│   │   ├── Compensations
│   │   └── Listeners (onStart, onComplete, onError)
│   ├── Async Actions: ordered Actions, run once the transition has committed
│   ├── Conditions (Pre/Post)
│   ├── Triggers (Manual, Event, Data)
│   └── Listeners (onStart, onComplete, onError, onRejected)
├── Trigger System
└── Compensation Engine
```

### 2.4 Execution Flow

1. **Transition Request** — initiated by a manual API call, an event handed to the machine, or a `processDataChange()` invocation.
2. **State Resolution** — determine current entity state via the configured `StateResolver<T>`, then draw the execution's id (§2.2.4).
3. **Pre-condition Evaluation** — validate transition eligibility. On failure, notify registered `onRejected` listeners and return a `TransitionResult` with `success() == false`; no compensations run because no action has executed, and the start hook is not notified because the transition never started.
4. **Listener Notification (start)** — notify registered `onStart` listeners; an async listener (§2.2.10) is submitted here rather than run.
5. **Action Execution** — execute the associated business logic. Every action, at every nesting depth, runs through one path in a fixed order:
    1. capture its compensation — the routing table its definition declared, with `getCompensation(entity, context)` folded in as the fallback where the definition left that slot open (§2.2.11) — and push it onto the rollback stack;
    2. record its qualified path on the executed path;
    3. push its id onto the nesting stack;
    4. execute;
    5. pop the nesting stack.
   Capturing before execution means an action that throws partway through producing side effects still has its rollback invoked; an action needing completion-time state writes that state into the entity or context during `execute` and reads it back in the compensation, which sees the same references `execute` ran against. Recording before execution means an action that throws still appears on `executedPath` — it did run, and its compensation is on the other list. Pushing the nesting stack for every action means an operation's or a choice's members are qualified beneath it. The action's own listeners (§2.2.10) are notified from inside its nesting scope, so each notification's path is the action's own; where the call site maps the context, a mapper's `mapFrom` runs only once those notifications are closed, since a `mapFrom` failure is the parent's and must not turn the child's completion into an error as well. An action with a loop runs this sequence once per iteration, its condition checked before each (§2.2.5.2). Step 5 is synchronous throughout: work nothing waits for is the transition's async actions, which start at step 9.
6. **Post-condition Evaluation** — validate successful completion. On failure, run registered compensations in LIFO order; the entity's state field is **not** updated.
7. **State Application** — invoke the `StateApplier<T>` to write the new state to the entity. The transition is now considered committed.
8. **Listener Notification (complete)** — notify registered `onComplete` listeners, then source-state `onExit` listeners, then target-state `onEntry` listeners; an async listener is submitted here rather than run.
9. **Async Actions** — submit the transition's async actions, if it declares any, as the last thing before control returns to the host (§4.5.3). Nothing waits for them, and nothing they do changes the result.

A transition that fails at any point from step 5 onwards notifies registered `onError` listeners instead of `onComplete`, after its compensations have run, notifies neither state hook — the entity never left its state — and starts none of its async actions. Steps 4 and 8 pair up: every start notification is followed by exactly one of the two terminal ones, and a rejection at step 3 notifies `onRejected` and nothing after it (see §2.2.10).

### 2.5 Error Handling and Compensation

- **Exception Propagation** — controlled exception handling with compensation triggers.
- **Compensation Stack** — LIFO execution of registered compensation actions.
- **Exception routing** — each entry on the stack picks its rollback from the failure that ended the transition: the first route whose exception type matches, otherwise the action's unconditional compensation (§2.2.11). An entry that has nothing to answer with is skipped and stays off `compensatedPath`; one whose compensation throws stays on it and is also listed on `compensationFailures` (§2.2.11).
- **Validation vs. runtime errors** — `TransfluxValidationException` is thrown for definition/lookup errors; all other failure modes (failed conditions, failed actions, post-condition violations, unhandled exceptions inside an action body) are reported through `TransitionResult` after compensation has run. Two things are thrown instead: `TransfluxReentrancyException` (§2.1.3), raised before the execution starts, and a `java.lang.Error`, rethrown after the rollback (§2.2.11).

**A transition has no failure target; the host fires the follow-up.** A failed transition leaves the entity in its source state, with the failure on `TransitionResult.error()`. Moving the entity on - to a `payment-failed` state, say - is a second transition, declared like any other and fired by the host once it has read the error:

```java
TransitionResult<Subscription> result = stateMachine.entity(subscription).fire("activate", context);
if (!result.success() && result.error() instanceof PaymentDeclinedException) {
    stateMachine.entity(subscription).fire("mark-payment-failed");
}
```

Nothing inside the failed transition can do this for it: a transition has one target, and its compensations and listeners run while the reentrancy guard (§2.1.3) still holds the entity. A compensation may change the entity's data on the way out; it cannot express another transition.

### 2.6 Definition Sourcing

The YAML DSL needs bytes; Transflux does not impose where those bytes live. The framework owns parsing and validation; a host-supplied `DefinitionSource` SPI owns retrieval. This lets a host back state-machine definitions with classpath resources (the common default), the filesystem, a relational database, a Git repository, an object store, an HTTP API, or any composition of these — without requiring the framework to know about any of them.

#### 2.6.1 The `DefinitionSource` Contract

```java
@FunctionalInterface
public interface DefinitionSource {
    Optional<DefinitionResource> open(String identifier);
}

public final class DefinitionResource implements AutoCloseable {
    public DefinitionResource(String identifier, InputStream bytes);
    public DefinitionResource(String identifier, InputStream bytes, String location);

    String identifier();                // what error messages name the document by
    InputStream bytes();                // the raw YAML, read once
    String location();                  // nullable; where the answering source found it, for people reading an error
    @Override void close();             // closes the stream
}
```

The identifier names what was asked for; the location names where it was found — a path, a URL, a table and key — which matters once a composite scans several sources for one identifier. An empty `Optional` means the source has no such document, and only that. A document that exists but cannot be read, or an identifier the source refuses, is thrown — a failure is never reported as a miss. The SPI and the ships-with sources live in `transflux-yaml`, package `org.transflux.yaml.source`; nothing in the core module consumes them.

#### 2.6.2 Identifier Model

Identifiers passed to `open(...)` are **opaque, source-defined strings**. The framework imposes no path semantics — no relative-path resolution, no implicit `.yml` suffix, no slash interpretation. An `imports:` entry (§3.1.4), and the root identifier a host passes to the loader, is handed verbatim to the configured source.

Hosts can therefore choose URI-like schemes (`db://workflows/subscription`, `git://main/operations/payment.transflux.yml`), bare ids (`subscription`, `payment-flow`), or filesystem-style paths (`components/shared-components.transflux.yml`) — whichever fits the source.

#### 2.6.3 Ships-With Implementations

- **`ClasspathDefinitionSource`** — the identifier is a classpath resource name, looked up through the thread context class loader current at construction, or a class loader the host passes. Location is the resource URL.
- **`FileSystemDefinitionSource(Path root)`** — the identifier is a path relative to `root`. One that is absolute, drive-rooted, or carries a `..` segment anywhere is refused with a `TransfluxValidationException` rather than reported missing; one the platform cannot spell as a path at all - `db://x` on Windows - names no file and is a miss, so a composite goes on to its next source. A symbolic link beneath the root, a Windows junction included, is followed only when its target stays under the root; one leading out of it is refused. The root itself may be a link. Location is the file's path.
- **`CompositeDefinitionSource.of(sources...)`** — an ordered list of sources, each asked for the identifier as given; the first to find the document wins.

Hosts implement their own for database / Git / remote sources.

**Composite lookup.** A source that throws ends the search, since a failure is not a miss. A host that wants a scheme — `db:` for one source, files for the rest — writes a source that recognises it and returns empty for anything else, and lists it ahead of a `FileSystemDefinitionSource`, which refuses an absolute identifier or one with a `..` segment rather than missing it.

**The order is a trust decision.** An earlier source shadows a later one, so a writable directory listed ahead of the classpath overrides what the application ships. A definition is code (§3.9); the framework accepts that the host sources definitions only from places it trusts and orders them accordingly.

#### 2.6.4 Error Reporting

Every validation error raised against a definition loaded through a `DefinitionSource` names the resource it is in and the import chain that reached it. A condition descriptor failing inside `db://workflows/subscription`, imported by `git://main/shared.transflux.yml`, which the root `git://main/root.transflux.yml` imports, surfaces as:

```
git://main/root.transflux.yml -> git://main/shared.transflux.yml -> db://workflows/subscription:12:9: condition 'foo': ...
```

An error the loader raises is a `DefinitionLoadException`, a `TransfluxValidationException` whose message leads with where the problem is written — the importers, root first, then `identifier:line:column: declaration path: problem`, the source's location beside the identifier when it differs — and which carries each part as an accessor, the chain as `getImportChain()`. A source that fails to open a document is reported the same way, the source's own exception as the cause: at the import's line for an import, by the identifier alone for the root. A rejection thrown by a definition call the loader makes on behalf of an entry is reported at that entry's line; one refusing an id as already taken also names where the load first declared it, anywhere in the import graph. A failure raised later, by the host's `build()` or `replaceDefinition(...)`, carries the build's own message: the loader returns a definition and never builds one. That message names no file or line; it names what it refuses by id, and where the check knows it, by the path to it - `transition 't' > choice 'c' > branch 'b' references branch condition 'x', which is not a registered condition` - so an author finds it by searching for the id.

#### 2.6.5 Caching

The loader parses each resource exactly once per load. It does **not** cache parsed definitions across loads; a swap (§2.7) re-loads through the source on every call. Sources are free to cache bytes themselves; the framework treats every `open(...)` as a fresh request.

### 2.7 State Machine Handle

`StateMachine<T>` is the **host-facing handle**. The immutable, fully-built per-version data — states, transitions, registries, resolved bound steps and operations — lives in an internal `StateMachineSnapshot<T>` that the handle holds and atomically replaces. From the host's point of view, a `StateMachine<T>` is one logical entity over the lifetime of the JVM; what's behind it can change.

#### 2.7.1 Snapshot Semantics

- **Every external entry point** (`entity(...)`, `resolveCurrentState(...)` and the metadata getters) captures the current snapshot at the top of the call and runs against that snapshot for the duration of the call. The `EntityBinding` that `entity(...)` returns is such a capture: its `transitionTo(...)`, `execute(...)`, `fire(...)`, `processEvent(...)` and `processDataChange(...)`, and the queries `canTransitionTo(...)`, `canFire(...)` and `availableTransitions(...)`, run against the snapshot `entity(...)` captured. A swap mid-call does not affect the in-flight call.
- **The executing transition** holds the snapshot it was constructed with; every callback into it — member dispatch, compensation drains, condition evaluations — resolves against that snapshot. An execution that started before the swap finishes against the pre-swap topology.
- **New invocations** after the swap see the new snapshot.

#### 2.7.2 Replacing the Definition

```java
public interface StateMachine<T> {
    long getGeneration();
    long replaceDefinition(StateMachineDef<T> newDef);
    // ... existing API ...
}
```

`replaceDefinition(newDef)` holds a lock for its whole run, so concurrent swaps are serialised, and:

1. **Enforces entity-type compatibility**, once it has refused a closed state machine (§2.7.6). The new def's entity type must be `==` the handle's. Replacing a `StateMachine<Foo>`'s definition with a `StateMachineDef<Bar>` — even a `Bar` that extends `Foo`, or a `Foo` subtype — is rejected with a `TransfluxValidationException` naming both classes. The entity type is the handle's identity contract; widening or narrowing it would break every host call site that already holds the handle. This is why **every definition declares its entity type**: `Transflux.defineStateMachine(Class)` takes it as a required argument.
2. **Validates and builds the new def in full.** All build-time checks (state graph coherence, condition resolution, member references, context compatibility, cycle detection, id uniqueness) run, and the new `StateMachineSnapshot<T>` is constructed, before anything is installed. A `TransfluxValidationException` thrown here leaves the current snapshot in place; the swap did not happen.
3. **Installs** the executor the new def asks for (§2.7.6), then the new snapshot, each with a volatile write. The previous snapshot's in-flight executions retain their reference and continue uninterrupted.
4. **Increments `getGeneration()`** and returns the new generation number for the caller's diagnostics, audit logs, and metrics.

`getGeneration()` starts at `1` after `build()` and increments by exactly `1` per successful swap; failed swaps do not increment it. Generation numbers are monotonic per-handle and are not comparable across handles.

#### 2.7.3 Use Cases

- **Java DSL hot-swap (1.0).** Host builds a fresh `StateMachineDef<T>` (manually, or by re-running its own configuration code against new inputs) and calls `sm.replaceDefinition(newDef)`. Useful for admin endpoints, blue/green topology testing, config-driven workflow changes, and integration tests that replay multiple topologies against a fixed entity.
- **YAML hot-swap (1.0).** Host loads YAML via its `DefinitionSource`, builds a `StateMachineDef<T>` via the YAML loader, and calls `sm.replaceDefinition(newDef)`. The mechanism is identical — YAML is just one source of defs.
- **Automatic watcher-driven reload (Post-1.0).** A `ReloadableDefinitionSource` extension (§7.2) exposes a change-notification hook; a host-supplied or framework-supplied driver calls `replaceDefinition` when the source reports a change.

#### 2.7.4 Concurrency Guarantees

- `replaceDefinition` is safe to call from any thread. Concurrent swaps are serialised internally; only one wins per generation increment.
- `getGeneration()` returns a `long` that is a coherent read of the current generation.
- The handle imposes no host-side synchronisation requirement for ordinary reads.
- **One definition object may be built by several threads at once.** A build only reads the definition and keeps everything it produces to itself, so the same `StateMachineDef` may go to `build()` and to any number of state machines' replacements concurrently. What is not safe is changing a definition while it is being built: a definition is a builder, and concurrent use of it is the host's to manage.
- **In-flight isolation:** an execution started against generation N runs against generation N's snapshot regardless of how many swaps happen during it. That includes an `EntityBinding` obtained from `entity(...)`: it runs on the snapshot it captured, however late its terminal method is invoked.
- The reentrancy guard and the ban on driving the machine from its own async work (both §2.1.3) key on the **handle**, so a swap does not open either of them: an execution in flight against generation N still rejects a reentrant call that arrives after the swap to N+1, and an async action submitted under generation N may not drive generation N+1 either.

#### 2.7.5 What Replacing the Definition Does *Not* Do

- It does **not** migrate, freeze, redirect, or otherwise act on entities currently in states that the new def may have removed or renamed. The framework treats this as a host concern, identical to the equivalent in a host that does not use Transflux: if you change the meaning of "state X" or remove it, you owe your entities a migration story. Transflux's job is to make the swap atomic and to keep in-flight transitions correct against the topology they started under; everything else is application-level.
- It does **not** invalidate, drain, or wait for in-flight executions. Long-running stays a non-goal (§1.3).
- It does **not** notify listeners. Listener delivery is per-execution, not per-handle.

#### 2.7.6 Executor Ownership

The executor a transition's async actions and async listeners run on belongs to the **handle**, not to a snapshot. The definition in force decides it, and a replacement that declares another installs it with the snapshot.

- A definition needs an executor when it declares a transition's async actions or an async listener, or supplies one through `withAsyncExecutor(...)`; `withAsyncPool(...)` only sizes the pool such a definition gets. A generation-1 definition with no async work therefore leaves the handle without an executor, and a generation-2 definition that declares some gets one at the swap.
- A replacement's async configuration takes effect at the swap:

  | The replacement declares | The executor after the swap |
  | --- | --- |
  | `withAsyncExecutor(e)`, `e` being the executor in force | unchanged |
  | `withAsyncExecutor(e)`, any other `e` | `e` |
  | `withAsyncPool(...)` and async work, the pool in force being its equal | unchanged |
  | `withAsyncPool(...)` and async work, otherwise | a new pool of that size |
  | neither, and async work | the default pool, unless the pool in force was built at the default sizing |
  | no async work, with or without a pool size | unchanged |

  The definition alone decides, as it would at `build()`: dropping a size at a reload returns to the default pool, and dropping a host executor does too. A default pool in force stays when the definition names no size, even if the processor count it was sized for has changed. A host whose executor or thread factory has to survive a YAML reload applies it to the loaded definition before installing it - `sm.replaceDefinition(loader.load(id, Order.class).withAsyncExecutor(shared))` - since a document has no way to name either. Two pools are equal when their sizes are and their thread factories are, by `equals` - the same instance, unless the factory's class defines equality otherwise. A host that wants a reload to keep its pool passes the same factory instance to each definition; a factory created inside the definition code builds a new pool at every swap. A YAML document names no factory, so an unchanged `config.async` keeps the pool.
- **What the swap lets go of.** A pool the framework built for an earlier definition is shut down at the swap without waiting: the work already queued on it still runs, and a submission that read it just before the swap goes to the executor installed instead. New work, whichever generation submits it, goes to the executor installed. A host's executor is never shut down by the framework.
- `close()` shuts down the pool in force, when the framework built it, and waits for it and for every pool a swap shut down that has not finished yet, all within one shutdown window. A host-supplied executor is left running, as always. Async work submitted after a close meets a refusal from the shut-down pool, and runs on the calling thread instead (§2.2.10, §4.5.3.1).
- **A closed state machine refuses a replacement.** Closing ends a handle's life: a definition installed afterwards would either declare async work against no executor at all, or have a pool built for it that nothing would ever shut down. A host that needs another definition builds another handle.

The alternative — an executor per snapshot — was rejected. A snapshot is never explicitly retired, so its pool would either be shut down while an in-flight pre-swap transition could still submit to it, or be retained for every generation the handle ever ran. Because every submission reads the handle's executor, in-flight work of an earlier generation moves to the new executor at the swap instead.

---

## 3. YAML-based DSL Specification

The YAML-based DSL provides a declarative approach to defining state machines, transitions, and operations. It supports modular definitions with imports and references for reusability.

### 3.1 Documents and Component Libraries

Components are declared once and referenced wherever they are needed — across operations, transitions and state machines. A document that declares components and no state machine is a **library**; a state machine document imports libraries and may declare components of its own in the same sections.

#### 3.1.1 Document Structure

Every document has one shape:

<!-- corpus: none -->
```yaml
apiVersion: transflux/v1        # required in every document

imports:                        # optional (§3.1.4)
  - components/shared-components.transflux.yml

steps: [ ... ]                  # six component sections, each optional, in any document
operations: [ ... ]
choices: [ ... ]
conditions: [ ... ]
triggers: [ ... ]
listeners: [ ... ]

stateMachine: { ... }           # the root document only (§3.2)
```

The document handed to the loader is the **root** and must carry `stateMachine:`; an imported document must not. Everything a state machine configures about itself — its global listeners (§3.7) and its `config:` (§3.8) included — sits inside `stateMachine:`, so a library has nothing to say about either. A library names no entity type: its classes are checked against the root's `entityType` when the root is loaded. Unknown keys are errors at every level, and name the keys allowed where they were found; a document is documented with YAML comments.

A document is UTF-8 text, or UTF-16 with a byte-order mark; bytes that are not valid in the encoding read are refused rather than replaced. A document holds at most 3,145,728 code points unless the host sets another limit through `YamlDefinitionLoader.Builder.withCodePointLimit(int)`; only the root holds states and transitions, so a generated state machine is what reaches it, and one over the limit is refused as such. It is plain YAML: exactly one document per resource, no anchors or aliases, no merge keys (`<<`), no tags beyond the core schema's (`!!str`, `!!int` and the like), and no key written twice in one mapping. Each is refused at its line rather than interpreted. Reuse is what imports and registrations are for (§3.1.4); YAML-level templating is a Post-1.0 theme (§7.2).

**Naming, and the schema editors read.** A document is named `*.transflux.yml` by convention. The loader reads any identifier (§2.6.2); the suffix is what lets an editor find the schema by file name. The format's JSON Schema — JSON Schema 2020-12 — is published at `https://vdenisov.github.io/transflux/schema/transflux-v1.schema.json` and ships in the `transflux-yaml` jar as `org/transflux/yaml/transflux-v1.schema.json`. An editor maps the `*.transflux.yml` pattern to it, or a document names it on its first line: `# yaml-language-server: $schema=https://vdenisov.github.io/transflux/schema/transflux-v1.schema.json`. The schema is for editing; the loader is the validator. The schema admits everything the loader accepts, with one exception: a bare `true` or `false` where text is expected, and a quoted boolean or number, are flagged although the loader reads them — no author writes one on purpose, and admitting them would put `true` / `false` into every id's autocomplete. It cannot see what only loading shows: a class that does not load or does not fit its position (§3.1.5), an expression that does not parse, an import that is missing or circular, an id declared twice, and the YAML features refused above.

A library:

<!-- corpus: components/shared-components -->
```yaml
# components/shared-components.transflux.yml
apiVersion: transflux/v1

steps:
  - id: prepare-notifications
    class: com.example.steps.PrepareNotificationsStep

  - id: send-notifications
    class: com.example.steps.SendNotificationsStep

  - id: charge-card
    class: com.example.steps.ChargeCardStep
    context: com.example.contexts.BillingContext
    compensation: com.example.compensations.RefundCompensation
    listeners:
      onError:
        - charge-audit

  - id: validate-prerequisites
    class: com.example.steps.ValidatePrerequisitesStep
    compensation: com.example.compensations.ValidationCompensation

# Declarative containers; members run in declaration order (§3.4.2)
operations:
  - id: notification-flow
    actions:
      - run: prepare-notifications
      - run: send-notifications

# First-matching-branch actions (§3.4.3)
choices:
  - id: tier-routing
    branches:
      - id: premium
        condition:
          spel: "customerTier == 'PREMIUM'"
        actions:
          - run: notification-flow
    onNoMatch: SILENT

conditions:
  - id: payment-method-valid
    class: com.example.conditions.PaymentMethodValidCondition

  - id: high-priority
    class: com.example.predicates.HighPriorityPredicate

  - id: business-hours
    spel: "T(java.time.LocalTime).now().hour >= 9 && T(java.time.LocalTime).now().hour < 17"

triggers:
  - id: manual-cancel
    type: manual
    preConditions:
      - support-user-authorized

  - id: payment-method-validated-event
    type: event
    event: PAYMENT_METHOD_VALIDATED
    filter:
      spel: "#event.validation == 'CONFIRMED'"
    context: com.example.contexts.ActivationContext
    input:
      subscriptionId: "#event.subscriptionId"

  - id: data-priority-change
    type: data
    condition:
      spel: "status == 'READY_FOR_ACTIVATION' && priority > 5"
    context: com.example.contexts.ActivationContext
    input:
      subscriptionId: "#entity.id"

# One pool for all three listener categories. The category is read off the interface the class
# implements; `type: state | transition | action` is required only when it implements several.
listeners:
  - id: audit-start
    class: com.example.listeners.TransitionStartListener

  - id: charge-audit
    class: com.example.listeners.ChargeAuditListener

  - id: subscription-activated
    class: com.example.listeners.SubscriptionActivatedListener
    async: true
```

`steps:`, `operations:` and `choices:` are the three **declaration** forms of one concept: a step is an imperative action, an operation is a declarative one, a choice is the declarative variant that runs its first matching branch (§2.2.5). All three register into one id namespace and are referenced the same way, so nothing downstream needs to know which section an id came from. There is no section for "a step used as an operation": any action attaches wherever an action is accepted, so an alias whose only content is a reference has nothing to add.

Any registered component may carry `context:`, the context type it was written against — the typed registration of §4.1.1. Without one it is registered against `Object` and must tolerate any context, `null` included (§2.2.7).

#### 3.1.2 Component Reference Grammar

Any position that expects a component accepts **either** a reference or a declaration in place. This is the YAML spelling of the split the Java DSL makes with its verbs (§2.2.6): a **reference** names a component declared elsewhere and says nothing about the form it was authored in; a **declaration** brings a new one into existence at that position. Inline declarations are first-class throughout the DSL; they are essential to keep simple cases readable (a lesson learned the hard way with overly-modularized BPMN dialects).

**1. Conditions, triggers and listeners — a string references, a block declares.**

<!-- corpus: condition-and-trigger-references -->
```yaml
preConditions:
  - payment-method-valid                  # reference
  - id: has-payment-method                # declaration
    class: com.example.conditions.HasPaymentMethodCondition

triggers:
  - manual-cancel                         # reference — the same trigger may sit on several transitions
  - id: end-of-trial-cron                 # declaration
    type: manual
```

**2. Actions — a verb-keyed entry in an `actions:` list.** A bare string cannot carry the distinction where every entry is already a block, so each one is keyed by the verb that names what it does, and that key carries the id. The four verbs are the Java DSL's, unchanged:

<!-- corpus: none -->
```yaml
actions:
  - run: charge-card                # reference — the callee's form is its own business
    input: { amount: "#context.total" }   # optional mapping at the call site (§3.5.2)

  - step: lock-resources            # declaration, imperative
    class: com.example.actions.LockResourcesStep

  - operation: notify-flow          # declaration, declarative
    actions:
      - run: send-notifications

  - choice: tier-routing            # declaration, first-matching-branch
    branches: [ ... ]
```

Why a verb rather than inferring from content: `id` would otherwise mean two opposite things. Under a reference it *resolves* the id of a registration; under a declaration it *names* a new action by its position (§2.2.1). Inferring which from the presence of sibling keys makes forgetting `class:` degrade silently into a reference, and makes "unknown action id" and "id already declared" indistinguishable to a validator that has to guess the author's intent. The verb states it, and — as in the Java DSL — lets a reader tell the two apart without reading the arguments. An `actions:` list is the only position an action occupies: a transition's body is one (§3.3.1), so there is no single-action key and no string shorthand.

**What an inline declaration is visible to.** Nothing reaches an action, a condition or a listener declared inline, so none claims an id beyond its position. A trigger declared inline is reached by the host firing it, so it claims its id state-machine-wide:

| Declared inline | Its id is unique | Visible to |
| --- | --- | --- |
| an action (`step:` / `operation:` / `choice:`) | under its parent, a segment of its qualified path (§4.5.2.5) | nothing; `run:` names registrations only |
| a condition | within its list (one transition's `preConditions:`, its `postConditions:`, one trigger's conditions) | nothing |
| a listener | within its hook's list | nothing; a hook's references name registrations only, so a listener serving several hooks is registered |
| a trigger | across the state machine | its transition alone; a host fires it by its id |

A reference that reaches for a trigger declared inline from outside is an error that says so - *declared in place on transition 't'* - rather than an unknown id. What is shared is registered.

**Class-valued keys.** Where a key's value can only ever be a class, it is the bare class name: `context:`, `compensation:`, a route's `exception:`, and the `mapper:` of a `run:` entry or a trigger. `class:` and `bean:` appear as keys in two roles only — as the defining key of a component entry, one excluding the other, and as alternatives among several (`class` / `bean` / `spel` on a state resolver, a filter or a condition) (§3.1.5). A bare string is therefore an id wherever a pool exists to resolve it and a class name where none does; the two never share a position.

**Rules:**
- Ids are unique within their namespace across the root document and everything it imports, and every namespace is state-machine-wide (§2.2.1): states, transitions, triggers and registered listeners have one each; registered actions and registered conditions share one. An action, a condition or a listener declared inline is unique only under its parent or within its list (§4.5.2.5).
- A declaration's `id` is **required**, except on an inline expression-based condition, which is named by its text (§2.2.1).
- An entry in an `actions:` list carries **exactly one** of `run`, `step`, `operation` or `choice` — the same "exactly one of" rule a condition block obeys for `class` / `bean` / `spel`.
- Actions carry no `type:` discriminator; the declaring verb names the form. `type:` survives on triggers, where `manual` / `event` / `data` are genuinely different kinds of one component, and on a listener whose class leaves its category ambiguous.
- Listeners belong to an action's *declaration*. On a `run:` entry they are an error: a reference carries the callee's listeners with it (§3.7).

#### 3.1.3 Component References in Context

<!-- corpus: references-in-context -->
```yaml
operations:
  - id: activation-operation
    actions:
      - run: prepare-event-actor      # a step
      - run: validate-prerequisites   # a step
      - run: notification-flow        # an operation — same spelling
      - run: tier-routing             # a choice — same spelling

stateMachine:
  transitions:
    - id: draft-to-active
      from: draft
      to: active

      actions:
        - run: activation-operation

      preConditions:
        - checkout-fulfilled
        - business-hours

      postConditions:
        - subscription-features-activated

      triggers:
        - checkout-event
        - data-priority-change

      listeners:
        onStart:
          - audit-start
        onComplete:
          - audit-complete
```

#### 3.1.4 Library Imports

Each entry is an **opaque identifier** handed verbatim to the configured `DefinitionSource` (§2.6). The framework does not interpret it as a filesystem path, classpath resource, or URI — that's the source's job. A filesystem-style example reads naturally and is the most common default (`ClasspathDefinitionSource` interprets such strings as classpath resources, `FileSystemDefinitionSource` interprets them as paths under a configured root), but any string the configured source understands is valid: `db://workflows/subscription/imports/payment`, `git://main/operations.transflux.yml`, and so on.

<!-- corpus: imports -->
```yaml
apiVersion: transflux/v1

imports:
  - components/shared-components.transflux.yml
  - components/subscription-specific-components.transflux.yml
  - operations/subscription-operations.transflux.yml

stateMachine:
  id: subscription-state-machine
  entityType: com.example.Subscription

  transitions:
    - id: trial-to-active
      from: trial
      to: active
      actions:
        - run: activate-subscription
      preConditions:
        - payment-method-valid
        - subscription-specific-validation
      triggers:
        - end-of-trial-cron
```

A library may import libraries. Imports are read depth first, each before the document importing it. Each resource is read once per load, keyed by the identifier the `imports:` entry wrote, so two import paths arriving at the same library are legal and declare its components once; two identifiers a source resolves to one document are two documents to the loader, since identifiers are opaque. A missing import, one the source refuses, a circular import, and an imported document that carries `stateMachine:` are errors at the line that wrote them, naming the import chain (§2.6.4).

#### 3.1.5 Classes and Beans Named by a Document

A class name in a document is loaded through the class loader the host gives the loader — the thread context class loader current when the loader was built, by default — and a class whose instance the definition needs is created through a `ComponentFactory` (§6.2): its accessible no-argument constructor, by default, or whatever the host's factory hands out, which need only be usable at the position, so a container's proxy for the class will do. A class is named by its binary name, a nested class with `$` (`com.example.Listeners$AuditListener`); the dotted form Java source writes is accepted too, its dots read as `$` from the right until a class loads. A class that cannot be loaded, mentions one that cannot (an absent optional dependency), is not of the type its position takes, or cannot be instantiated is an error at the line that named it. The one class a document has built that is not a component is the callee's context an `input:` block fills (§3.5.2): it is data, so it is instantiated directly rather than through the factory.

Wherever `class:` names a component — a step, a listener, a condition, a state resolver or applier, an event trigger's filter — `bean:` may name one instead, the two excluding each other. The name goes to the loader's bean resolver (§3.9), not to the factory, so a document can tell apart two beans of one class, which a factory handed the class cannot. It is resolved while the document is loaded, once per key: a singleton bean named at several positions is one instance at all of them. A loader without a resolver refuses the key at its line, as it does a name the resolver throws on or answers with `null`, and a bean that is not of the type its position takes. A class-valued key (§3.1.2) takes a class only.

<!-- corpus: beans -->
```yaml
steps:
  - id: charge-primary
    bean: stripeCharge        # two beans of one class, which class: could not tell apart
  - id: charge-fallback
    bean: adyenCharge

conditions:
  - id: within-credit-limit
    bean: creditPolicy
```

The loader then checks what javac would have checked for a Java host, as far as the class itself declares it — a bean's own class included:

| The class declares | Checked |
| --- | --- |
| concrete type arguments on the position's interface, directly or through a superclass | at load: the entity argument is `entityType` or a supertype of it (§4.1); a context argument is the context the position runs against or a supertype of it, a `mapper:` class's caller-context argument included; a `mapper:` class's callee-context argument is the callee's registered context or a subtype of it, where a document registers the callee |
| a type variable there, or nothing at all — a generic class named raw, a bean that is a lambda or a proxy | at runtime: the framework's context checks at dispatch; an entity mismatch surfaces as a `ClassCastException` from inside the component |

A component registered without `context:` is registered against `Object`, as the untyped Java registration is, and its class is checked against `Object`: a step or condition written against a context class declares it with `context:`. What is declared on it — its compensation, its listeners, a trigger's conditions — runs against `Object` and is checked against it, as the Java configurer it maps to would check it; so is a transition or action listener registered without `context:`, since the untyped Java registration takes one typed against `Object`.

### 3.2 State Machine Definition

#### 3.2.1 Basic Structure

> Note: a document defines at most one state machine, and only the root document defines one (§3.1.1).

<!-- corpus: state-machine -->
```yaml
# subscription-state-machine.transflux.yml
apiVersion: transflux/v1

imports:
  - operations/subscription-operations.transflux.yml
  - triggers/subscription-triggers.transflux.yml
  - conditions/subscription-conditions.transflux.yml

stateMachine:
  # Both are optional, and are what the built StateMachine reports
  id: subscription-state-machine
  version: 1.0.0

  entityType: com.example.Subscription    # required; must be the class the host loads the document for

  # State resolver — read the current state
  stateResolver:
    class: com.example.resolvers.SubscriptionStateResolver
    # OR  spel: "status"

  # State applier — finalize the transition by writing the new state (optional, §2.2.12)
  stateApplier:
    class: com.example.appliers.SubscriptionStateApplier
    # OR  spel: "status"            # an assignable property path

  # listeners: { ... }                    # state-machine-wide listeners (§3.7)
  # config: { ... }                       # executor and trace logging (§3.8)

  states:
    - id: trial

    - id: active

    - id: suspended

    - id: cancelled

    - id: expired

  transitions:
    - id: trial-to-active
      from: trial
      to: active
      actions:
        - run: activate-subscription
      preConditions:
        - payment-method-valid
      triggers:
        - id: end-of-trial-cron
          type: manual

    - id: active-to-suspended
      from: active
      to: suspended
      # The body is a member list like any other (§3.1.2): reference, declare, or mix
      actions:
        - run: evaluate-risk
        - choice: branch-on-risk
          branches:
            - id: low-risk-retry
              condition:
                spel: "@riskService.isLowRisk(id)"
              actions:
                - run: schedule-retry-payment
          default:
            actions:
              - step: notify-user
                class: com.example.actions.NotifyPaymentIssueStep
      triggers:
        - id: payment-failed
          type: data
          condition:
            id: payment-has-failed
            class: com.example.triggers.PaymentFailedPredicate

    - id: suspended-to-cancelled
      from: suspended
      to: cancelled
      actions:
        - step: cancel-subscription
          class: com.example.actions.CancelSubscriptionStep
          compensation: com.example.compensations.RefundPartialFeesCompensation
      preConditions:
        - no-recovery-7-days
      triggers:
        - manual-cancel                   # registered once, attached here and below (§3.3.2)

    - id: active-to-cancelled
      from: active
      to: cancelled
      triggers:
        - manual-cancel

    - id: active-to-expired
      from: active
      to: expired
```

**Metadata.** `id` and `version` are optional and land on the runtime `StateMachine`, which reports `null` for whichever was not given. `version` is an opaque string the framework never parses or compares — a semantic version, a commit hash and a timestamp are all fine. It exists for the host that loads definitions from an external source (§2.6) and needs to know which one a machine is running: both belong to the *definition*, so after a replacement (§2.7) the machine reports the new definition's, and the framework logs id and version when a definition is built or swapped in.

**Resolver and applier expressions** are YAML's stand-in for the two lambdas a Java host writes (§2.2.12). Both evaluate against the entity as root. The resolver's result is the state id — an enum contributes its `name()`, anything else its `toString()`. The applier's expression is an assignment *target*: the framework assigns the new state id through it, and SpEL's standard conversion turns the string into an enum-typed property. Anything computed, or any pairing the two expressions cannot say, is a class.

#### 3.2.2 State Configuration

<!-- corpus: state -->
```yaml
states:
  - id: active
    # State entry/exit listeners (see §3.7)
    listeners:
      onEntry:
        - subscription-activated
      onExit:
        - subscription-deactivated
```

### 3.3 Transition Configuration

#### 3.3.1 Basic Transition

<!-- corpus: transition -->
```yaml
transitions:
  - id: trial-to-active
    from: trial
    to: active

    # The context type a firing must supply. Omitted: any context, or none.
    # java.lang.Void: the transition rejects a non-null context (§4.5).
    context: com.example.contexts.ActivationContext

    # The body: an ordered member list in the grammar of §3.1.2. Optional.
    actions:
      - run: activate-subscription

    # Run once the transition has committed; nothing waits for them (§4.5.3). Optional.
    asyncActions:
      - run: send-welcome-email

    preConditions:
      - payment-method-valid

    postConditions:
      - milestones-activated

    triggers:
      - end-of-trial-cron                 # a registered trigger, by id

      - id: external-activation           # declared in place
        type: data
        condition:
          id: subscription-activated-externally
          class: com.example.triggers.SubscriptionActivatedCondition
        input:                            # builds the ActivationContext declared above
          subscriptionId: "#entity.id"

    listeners:
      onStart:
        - audit-start
      onComplete:
        - audit-complete
```

A transition declares no compensation of its own (§2.2.11): rolling the body back as a unit is one wrapping `operation:` carrying the `compensation:`.

`from:` takes one state's id or a list of them. A transition listing several is still one transition (§2.2.4):

<!-- corpus: transition-several-sources -->
```yaml
transitions:
  - id: cancel
    from: [active, suspended]
    to: cancelled
```

#### 3.3.2 Manual Triggers

A `type: manual` trigger names an explicit invocation point. Even when a transition could be invoked through the bare `entity(e).transitionTo(...)` API, defining a manual trigger carries value: trigger-specific pre-conditions can be attached to it, and a transition listener can single the trigger out by reading it off its payload (§2.2.10). The trigger's id does **not** imply the library schedules anything — for example, `end-of-trial-cron` indicates that an external cron job invokes this trigger; the library does no scheduling itself (see §1.3 Non-Goals).

<!-- corpus: manual-trigger -->
```yaml
triggers:
  - id: manual-cancel
    type: manual
    preConditions:
      - support-user-authorized
```

A trigger registered under the top-level `triggers:` may be attached to several transitions and remains one trigger (§2.2.8). For a manual one that is the point: `manual-cancel` on both `active → cancelled` and `suspended → cancelled` lets the host fire it without knowing which state the entity is in, and the framework takes the attachment leaving the current state. Attaching one trigger, whatever its kind, to two transitions leaving the *same* state is an error (§2.2.8). When both transitions would run the same body, one transition listing both states (`from: [active, suspended]`) is simpler; a shared trigger is for bodies that differ.

#### 3.3.3 Event Triggers

Event triggers fire in response to events that the host publishes into the state machine via `processEvent(...)`.

<!-- corpus: event-trigger -->
```yaml
triggers:
  - id: payment-method-validated-event
    type: event
    event: PAYMENT_METHOD_VALIDATED
    context: com.example.contexts.ActivationContext   # what input: builds
    filter:
      spel: "#event.validation == 'CONFIRMED'"
      # OR  class: com.example.triggers.ConfirmedValidationFilter
    input:
      subscriptionId: "#event.subscriptionId"
      # OR, in place of input:  mapper: com.example.triggers.ActivationFromEvent
```

A `filter:` is not a condition (§3.6.1): it judges the event, so it has no id, cannot be referenced, and cannot reference a registered condition. Its class implements `BiPredicate<T, Object>` over `(entity, event)` or `Predicate<Object>` over the event alone, and not both; its expression sees the event as `#event` and no context, since none exists until the trigger is selected (§3.9).

The trigger whose filter passes builds the context of the transition it fires (§2.2.8), with the keys a `run:` entry builds a callee's with (§3.5.2): `input:` names the values of that context's components or properties, evaluated with the entity as the root, `#entity` and the event as `#event`, or `mapper:` names a `ContextMapper<T, Object, C>` class. The context is a registration's `context:`, or the transition's for a trigger declared in place, so `input:` needs one of the two; `mapper:` does not, but a registration attached to a transition declaring a context declares that context or a subtype of it, whichever key it uses (§2.2.8). The two exclude each other, and `output:` is refused: nothing waits to take a write-back. A transition declaring a context other than `Object` or `Void` needs one of them, and a `Void` one refuses both.

#### 3.3.4 Data Triggers

Data triggers fire when the host calls `entity(e).processDataChange()` and the trigger's condition matches the entity's current state.

> **Reminder:** Transflux does not watch entity fields, hook into ORM change tracking, or evaluate triggers automatically in 1.0 — data triggers are host-driven re-evaluation only (see §1.3 Non-Goals). The host's typical pattern is: update the entity → call `entity(e).processDataChange()` → framework evaluates the data triggers on transitions leaving the current state, in declaration order, and fires the first whose gate holds.

A data trigger's `condition:` follows the standard Condition Descriptor grammar (§3.6.1), against no context: the gate runs before the trigger is selected, so a class is a `Condition` over `Object` or a `Predicate` over the entity, never a `BiPredicate` over `(entity, context)`; a reference names a condition registered without a context; and an expression's `#context` reads `null`. The trigger whose gate holds builds its transition's context through `input:` or `mapper:`, as an event trigger does (§3.3.3), over the entity alone: an `input:` value has no `#event`.

<!-- corpus: data-triggers -->
```yaml
triggers:
  # A class — a full Condition<T, Object>: a gate runs before any context exists
  - id: priority-change-class
    type: data
    condition:
      id: priority-changed
      class: com.example.triggers.SubscriptionPriorityChangedCondition

  # A class — a lighter Predicate<T> over the entity, under the same key
  - id: payment-failed
    type: data
    condition:
      id: payment-has-failed
      class: com.example.triggers.PaymentFailedPredicate

  # Expression-based — inline SpEL; the one form that may omit its id
  - id: priority-change-expression
    type: data
    condition:
      spel: "status == 'READY_FOR_ACTIVATION' && priority > 5"
    context: com.example.contexts.ActivationContext
    input:                              # over the entity; there is no event
      subscriptionId: "#entity.id"

  # Reference to a registered condition
  - id: ready-and-high-priority
    type: data
    condition: ready-and-high-priority-condition
```

### 3.4 Action Definitions

There is one runtime concept — an action — declared in one of three forms (§2.2.5). A **step** is imperative: a Java class implementing `Step`, with no bound children. An **operation** is declarative: an ordered `actions:` list, where declaration order *is* execution order and the framework synthesizes the executable that walks it. A **choice** is the declarative variant whose ordering rule is "first matching branch" rather than "all, in order".

Every form attaches anywhere an action is accepted — as a member of a transition's body or its async actions, of an operation, or of a choice's branch. None needs a wrapper to reach a position another can occupy.

Whatever its form, an action's declaration — registered or in place — accepts the same keys around its own content: `compensation` and `compensationRoutes` (§3.4.2), `while` and `maxIterations` (§3.4.4), and `listeners` (§3.7). A registration also accepts `context` (§3.5.1); a declaration in place runs against the enclosing list's context and takes none.

#### 3.4.1 Steps

A step is declared under `steps:` and names a class. It is a leaf: it binds no children and runs no other action.

<!-- corpus: steps -->
```yaml
steps:
  - id: activate-subscription
    class: com.example.actions.ActivateSubscriptionStep
    context: com.example.contexts.ActivationContext

  - id: send-welcome-email
    class: com.example.actions.SendWelcomeEmailStep
```

#### 3.4.2 Operations

An operation is declared under `operations:` and carries an `actions:` list, holding at least one entry. Each entry is verb-keyed per §3.1.2 — `run:` to reference, `step:` / `operation:` / `choice:` to declare — and the list runs in declaration order.

A reference says nothing about the form of the thing it names: `run: notification-flow` reaches an operation and `run: charge-card` reaches a step, spelled identically, because which form the callee was authored in is a property of *its* declaration rather than of the call.

<!-- corpus: operations -->
```yaml
operations:
  - id: notify-flow
    context: com.example.contexts.NotificationContext
    actions:
      - run: prepare-notifications
      - run: send-notifications

  - id: complex-activation
    context: com.example.contexts.ComplexActivationContext

    actions:
      - run: prepare-event-actor
      - run: validate-prerequisites

      # A reference may build its callee's context with a class at the call site (§3.5.2)
      - run: charge-card
        mapper: com.example.mappers.BillingFromActivationMapper

      # Declared in place; the `step:` verb makes this one imperative
      - step: lock-resources
        class: com.example.actions.LockResourcesStep
        listeners:
          onError:
            - lock-failure-audit

      # Registered against a context of its own, so this position builds it (§3.5.2)
      - run: notify-flow
        input:
          subscriptionId: "#context.subscriptionId"

      - choice: priority-routing
        branches:
          - id: high-priority-branch
            condition:
              id: is-high-priority
              class: com.example.predicates.HighPriorityPredicate
            actions:
              - step: high-priority-processing
                class: com.example.actions.HighPriorityStep
              - step: urgent-notification
                class: com.example.actions.UrgentNotificationStep

          - id: medium-priority-branch
            condition:
              spel: "priority >= 5 && priority < 8"
            actions:
              - step: medium-priority-processing
                class: com.example.actions.MediumPriorityStep

          - id: vip-customer-branch
            condition: is-vip-customer          # a registered condition
            actions:
              - run: vip-processing
              - step: account-manager-notification
                class: com.example.actions.AccountManagerNotificationStep

        default:
          actions:
            - step: standard-processing
              class: com.example.actions.StandardProcessingStep
            - step: standard-notification
              class: com.example.actions.StandardNotificationStep

      - step: finalize
        class: com.example.actions.FinalizeActivationStep

    # Unconditional rollback for this operation — the fallback when no route below answers
    compensation: com.example.compensations.GeneralCompensation

    compensationRoutes:
      - exception: com.example.exceptions.RecoverableException
        compensation: com.example.compensations.RecoverableCompensation

      - exception: com.example.exceptions.GatewayException
        compensation: com.example.compensations.ReconcileLaterCompensation
```

> **Compensation routes are the routing table of §2.2.11.** Each `compensationRoutes:` entry is one route: `exception:` is the failure type it answers for, and `compensation:` is what it runs. Entries are tried in declaration order and the first match wins, so the list is ordered the way a Java `catch` chain is, and an entry behind one for the same type or a supertype is refused. The unconditional fallback is the owner's own `compensation:` key, exactly as in the Java DSL — there is deliberately no separate "for every exception" entry spelling, since an entry on `java.lang.Exception` and the `compensation:` key would then be two ways to say the same thing with an ordering question between them. The block is accepted on any action, not only on an operation.

> **An operation is always synchronous.** Every member of an `actions:` list runs in order and the list waits for each; there is no per-member flag. Work nothing waits for is a transition's `asyncActions:` (§3.3.1, §4.5.3), which start once the transition has committed — so a notification such as the one this operation would send belongs on the transition that runs it.

#### 3.4.3 Choices

A choice allows for complex decision-making with multiple conditions and a default fallback branch. It evaluates its branches' conditions in declaration order and executes the **first matching** branch, or the default branch if none match. It is a declarative action like any other, so it may be declared in place with the `choice:` verb (as below) or registered under `choices:` and referenced with `run:`.

<!-- corpus: choices -->
```yaml
operations:
  - id: priority-based-routing

    actions:
      - choice: multi-priority-routing
        onNoMatch: ERROR                  # only consulted when there is no `default:`
        branches:
          - id: critical-priority
            condition:
              id: is-critical-priority
              class: com.example.predicates.CriticalPriorityPredicate
            actions:
              - step: escalate-immediately
                class: com.example.actions.EscalateStep
              - step: notify-management
                class: com.example.actions.ManagementNotificationStep
              - step: expedited-processing
                class: com.example.actions.ExpeditedProcessingStep

          - id: high-priority
            condition:
              spel: "priority >= 8 && customerTier == 'PREMIUM'"
            actions:
              - step: priority-processing
                class: com.example.actions.PriorityProcessingStep
              - step: premium-notification
                class: com.example.actions.PremiumNotificationStep

          - id: vip-customer
            condition: is-vip-customer
            actions:
              - step: vip-processing
                class: com.example.actions.VipProcessingStep
              - step: account-manager-alert
                class: com.example.actions.AccountManagerAlertStep

          - id: time-sensitive
            condition:
              spel: "deadline.isBefore(T(java.time.LocalDate).now().plusDays(1))"
            actions:
              - step: urgent-processing
                class: com.example.actions.UrgentProcessingStep

          - id: business-hours
            condition: business-hours
            actions:
              - step: business-hours-processing
                class: com.example.actions.BusinessHoursProcessingStep
```

A branch carries an `id`, a `condition:` in the descriptor grammar (§3.6.1) and an `actions:` list; `default:` carries the list alone. Each of those lists holds at least one entry, and `branches:` at least one branch; only a transition's body may be empty. A branch is not an action (§2.2.5.1), so neither accepts `compensation:`, `listeners:` or a `context:` — those belong to the choice, or to the members.

**Execution Semantics:**
1. Branches are evaluated in the order they are defined.
2. The first branch whose condition evaluates to `true` is executed.
3. Once a branch is executed, no further conditions are evaluated.
4. If no branch conditions match, the `default` branch is executed.
5. If no `default` branch is defined and no conditions match, the outcome is set by `onNoMatch:` on the choice — the `NoMatchBehavior` enumeration in Java:
   - **`WARN`** (default) — log a warning and continue. The choice itself completes without dispatching any inner actions; its id is recorded on `executedPath`.
   - **`SILENT`** — same as `WARN` but without logging. Suits the guard pattern (`if (cond) { ... }` with no `else`), where a no-match is the deliberate, expected outcome.
   - **`ERROR`** — raise a transition failure. The choice fails, the enclosing action fails, and any registered compensations run.

#### 3.4.4 Loops

Any action declaration — a registration or an entry declared in place, in any form — may carry `while:`, a condition in the descriptor grammar (§3.6.1), and `maxIterations:`, a positive whole number; the action then repeats while the condition holds (§2.2.5.2). `maxIterations:` needs `while:` beside it. A `run:` entry carries neither: the loop belongs to the action's declaration, so every call site reaching a registered action loops it.

<!-- corpus: loops -->
```yaml
operations:
  - id: settle-period
    context: com.example.contexts.SettlementContext
    while: has-unreleased-entry               # a registered condition
    maxIterations: 1000                       # far above any real period: a guard, not a count
    actions:
      - step: release-next-entry
        class: com.example.actions.ReleaseNextEntryStep

steps:
  # Retry: the step swallows a retryable failure, which leaves chargeId unset
  - id: charge-card
    class: com.example.actions.ChargeCardStep
    context: com.example.contexts.PaymentContext
    while:
      id: not-charged
      spel: "#context.chargeId == null"
    maxIterations: 3
```

### 3.5 Context and Data Mapping

#### 3.5.1 Context Types

A context is a plain host class, and `context:` names it — a bare class name at every position, never an id: there is no pool of contexts, because nothing about a context is declared beyond its class.

| Position | `context:` means |
| --- | --- |
| a transition | the type a firing must supply (§3.3.1) |
| a registered component — any kind | the type it was written against (§3.1.1) |

A `step:` / `operation:` / `choice:` declared in an `actions:` list takes no `context:`: it runs against the enclosing list's context, as in Java (§4.5.2). An in-place step's `class:`, and any `compensation:`, may be written against that context or a supertype of it — an interface the context implements, or `Object` — and is handed the enclosing context as it is. An action that needs a context of its own is registered with `context:` and referenced with `run:`, building that context with `input:` or a `mapper:` where the enclosing context does not fit (§3.5.2).

#### 3.5.2 Mapping at a Call Site

A `run:` entry whose callee runs against a context of its own builds that context at the call, and may write results back when the callee returns. Mapping is a property of the call site, never of the callee (§4.5.2), and it has two spellings: `input:` and `output:` blocks of named values, or `mapper:` naming a `ContextMapper` class. An event or data trigger builds the context of the transition it fires with the same `input:` and `mapper:` keys (§3.3.3).

<!-- corpus: call-site-mapping -->
```yaml
operations:
  - id: charge-card
    context: com.example.contexts.PaymentContext
    actions:
      - run: authorize-payment

  - id: activate
    context: com.example.contexts.ActivationContext
    actions:
      # Named values build the callee's context; output writes results back
      - run: charge-card
        input:
          subscriptionId: "#context.subscriptionId"
          paymentMethodId: "#entity.paymentMethodId"
          currency: EUR                                 # a literal
        output:
          chargeId: "#result.chargeId"                  # caller.chargeId  <-  callee.chargeId

      # A class, for a mapping that needs logic or is shared between call sites
      - run: charge-card
        mapper: com.example.mappers.BillingFromActivationMapper
```

**`input:`** builds the callee's context, value by value. A record is built through its canonical constructor, and every component must be named — `null` for none. Any other class is built through its accessible no-argument constructor, and each key is written to a public setter or a public non-final field of that name, declared on a public class; a name with several setters is refused, since a value carries no type to choose one by. The class is the `context:` the callee is registered with, in the root document or any document it imports, and the loader checks every key against it: a misspelled key, a missing component or a `null` for a primitive is an error at its line. A callee registered without `context:`, or only through the Java DSL, gives `input:` nothing to build, and takes a `mapper:` class instead.

**`output:`** writes into the caller's context once the callee returned, each key a public setter or a public non-final field of it. It assigns *into* the caller's context rather than producing a new one, and that is not a limitation of the spelling: by the time a callee returns, that context is referenced by the host that will read results off it, by every compensation already on the rollback stack and by the enclosing actions, so a replacement object would carry values nothing looks at. Where the caller declares a context, the keys are checked at load; where it declares none, they are checked when the call runs, and the loader logs a warning saying so. `output:` requires `input:` beside it, and is an error on a top-level member of a transition's `asyncActions:`, which never writes back (§4.5.3.2).

**A value** is a SpEL expression when it starts with `#` or `@`, and a literal otherwise — text, a number or a boolean, converted to the type it is written into with SpEL's standard conversion, an enum constant's name included, once, at load, wherever that type is known there; `null` writes `null`. An expression has to be quoted, since an unquoted `#` starts a YAML comment, and a key left with no value is an error rather than a `null`. An expression may name only the variables bound where it is evaluated: an unbound one would evaluate to `null`, so `"#ff0000"` is refused rather than written as nothing, and text that starts with `#` or `@` has no literal spelling - a `mapper:` class builds such a value. An exception the callee's constructor, a setter or a method an expression calls throws reaches the transition as it is, so a compensation route matches its type. In `input:` the entity is the root, also bound as `#entity`, and the caller's context is `#context`; in `output:` the callee's context is the root, also bound as `#result`, and the caller's is `#context` (§3.9).

**`mapper:`** names a `ContextMapper` class (§4.5.2.1), instantiated as any `class:` key is, for a mapping that needs logic or one shared between call sites; where a document registers the callee, the context the class declares it produces is checked against the callee's at load (§3.1.5). It excludes `input:` and `output:`: the class writes back if it overrides `mapFrom`.

#### 3.5.3 Context Usage Examples

Applications must populate the context before execution and read results after completion:

```java
// Application populates context before execution
ActivationContext context = new ActivationContext();
context.setSubscriptionId(entity.getId());
context.setPaymentMethodId(entity.getPaymentMethodId());
context.setActivatedBy("SYSTEM");

// Execute transition with context
TransitionResult<Subscription> result = stateMachine
    .entity(entity)
    .transitionTo("active", context);

// Application reads results from context after execution
log.info("Activated subscription {} at {} with result {}",
    entity.getId(), context.getActivatedAt(), context.getActivationResult());
```

### 3.6 Conditions and Validators

#### 3.6.1 Condition Descriptor

A condition appears at six positions: a transition's pre- and post-conditions, a manual trigger's pre-conditions, a choice's branch, an action's loop, and a data trigger's gate, the one position that runs before any context exists (§3.3.4). They share a single grammar — the **Condition Descriptor** — with three forms: a reference to a registered condition, a condition object, and an expression. A condition object is one of three shapes: a `Condition<T, C>`, which also sees the transition it is evaluated for; a `BiPredicate<T, C>` over `(entity, context)`; or a `Predicate<T>` over the entity alone. The Java DSL takes the object, or a lambda, directly. A document names its class under `class:`, the factory (§6.2) turning the name into the object, or a bean under `bean:` (§3.1.5), and the loader picks the shape by the one of the three interfaces the class, or the bean's, implements.

<!-- corpus: condition-descriptor -->
```yaml
preConditions:
  # 1. Reference to a registered condition
  - payment-method-valid

  # 2a. A class: a Condition<T, C>, which also sees the transition it is evaluated for
  - id: payment-method-present
    class: com.example.conditions.PaymentMethodPresentCondition

  # 2b. A class: a BiPredicate<T, C> over (entity, context), or a Predicate<T> over the
  #     entity alone. A class implementing more than one of the three is refused, as a
  #     Java call passing it would be ambiguous.
  - id: payment-method-current
    class: com.example.predicates.PaymentMethodCurrentPredicate

  # 3. An expression — SpEL (§3.9); the one form that may omit its id
  - spel: "paymentMethodId != null"
```

**Resolution rules:**
- A **string** is a reference. A **block** is an inline declaration and carries exactly one of `class`, `bean` or `spel`.
- An inline declaration carries an `id`, unique only within its own list and claiming nothing in the namespace registrations share (§4.5.2.5); only the expression form may omit it, and is then named by its text (§2.2.1).
- In a list position (`preConditions:`, `postConditions:`) each element is a descriptor. In a single position (`condition:` on a branch or a data trigger, `while:` on an action) the key's value is one.

**Choosing a form:**
- A **`Condition<T, C>`** is the full shape: it may hold injected dependencies and tells apart the transitions it is attached to. In Java an instance attaches a configured, DI-wired object to one site without going through the `StateMachineDef.condition(id, ...)` registry.
- A **`BiPredicate<T, C>`** or **`Predicate<T>`** is the minimal shape, a boolean test.
- An **expression** is for one-off inline logic that doesn't justify a Java class.
- A **reference** shares a single definition across many positions.

One key looks like a condition and is not, because it does not judge `(entity, context)`: an event trigger's `filter:` judges the event (§3.3.3). It takes `class`, `bean` or `spel`, no id, and cannot reference a registered condition.

#### 3.6.2 Registered Conditions

<!-- corpus: registered-conditions -->
```yaml
conditions:
  - id: checkout-fulfilled
    class: com.example.conditions.CheckoutFulfilledCondition

  - id: milestones-activated
    class: com.example.conditions.MilestonesActivatedCondition
    context: com.example.contexts.ActivationContext

  - id: business-hours
    spel: "T(java.time.LocalTime).now().isAfter(T(java.time.LocalTime).of(9, 0)) and T(java.time.LocalTime).now().isBefore(T(java.time.LocalTime).of(17, 0))"
```

### 3.7 Listeners and Hooks

All three listener categories (§2.2.10) are written the same way: the owner carries a `listeners:` block keyed by its hooks, and each hook holds a list whose entries are a reference to a registered listener or a declaration in place (§3.1.2).

| Owner | Hooks |
| --- | --- |
| a state | `onEntry`, `onExit` |
| a transition | `onStart`, `onComplete`, `onError`, `onRejected` |
| an action's declaration — registered or inline, in any form | `onStart`, `onComplete`, `onError` |
| the state machine | `onAnyStateEntry`, `onAnyStateExit`, `onAnyTransitionStart`, `onAnyTransitionComplete`, `onAnyTransitionError`, `onAnyTransitionRejected`, `onAnyActionStart`, `onAnyActionComplete`, `onAnyActionError` |

<!-- corpus: listeners -->
```yaml
listeners:                                # the pool (§3.1.1)
  - id: state-audit
    class: com.example.listeners.StateAuditListener
  - id: subscription-activated
    class: com.example.listeners.SubscriptionActivatedListener
    async: true
  - id: activation-audit
    class: com.example.listeners.ActivationAuditListener

steps:
  - id: charge-card
    class: com.example.steps.ChargeCardStep
    context: com.example.contexts.BillingContext
    listeners:
      onError:
        - id: charge-audit                # declared in place
          class: com.example.listeners.ChargeAuditListener

stateMachine:
  # State-machine-wide listeners: they fire for every owner of their category,
  # after that owner's own
  listeners:
    onAnyStateEntry:
      - state-audit
    onAnyTransitionComplete:
      - id: transition-audit
        class: com.example.listeners.TransitionAuditListener
        async: true
    onAnyTransitionError:
      - id: transition-audit              # another hook, so another listener: the id is free here
        class: com.example.listeners.TransitionAuditListener
    onAnyActionError:
      - action-failure-audit

  states:
    - id: active
      listeners:
        onEntry:
          - subscription-activated
        onExit:
          - subscription-deactivated

  transitions:
    - id: trial-to-active
      from: trial
      to: active
      context: com.example.contexts.BillingContext    # the context charge-card is registered against
      listeners:                          # one registered listener at four hooks
        onStart:
          - activation-audit
        onComplete:
          - activation-audit
        onError:
          - activation-audit
        onRejected:
          - activation-audit
      actions:
        - run: charge-card                # charge-audit fires here, and at every other call site
```

**A listener entry** declared in place carries `id`, `class` or `bean`, and `async: true` to deliver it on the executor (§2.2.10). Its category is fixed by the hook it sits under, its class must implement that category's interface, and its context is its owner's — there is no `context:` key, as there is no context parameter on the Java configurer it maps to. A registered listener has no hook to read a category from, so it is read off the interface its class implements; a class implementing more than one names the category it is registered under with `type: state | transition | action`. A registered transition or action listener may carry `context:`; a state listener may not, since it is handed whichever context the transition carries (§2.2.10).

**The id names the listener, not the attachment** (§2.2.10). A registered listener may sit under any number of hooks on any number of owners, the state machine's own included, and whatever it declares — `async:` too — holds at each. `activation-audit` above is one listener at four hooks. A listener declared in place is referenced by nothing, and its id is unique only among its hook's entries: `transition-audit` above is two listeners, one per hook, which is what writing the declaration under each hook means. One class serving several hooks tells them apart by the phase in its payload.

**An action listener attaches to the action, not to the call site.** It is written on the action's declaration and fires wherever that action is invoked, so a `run:` entry carries the callee's listeners with it and accepts none of its own — `listeners:` on a `run:` entry is an error that names the action whose declaration it belongs on.

### 3.8 Global Configuration

`config:` sits inside `stateMachine:` — it configures this state machine, and a library has none.

<!-- corpus: global-configuration -->
```yaml
stateMachine:
  config:
    # Where async actions and async listeners run
    async:
      threadPoolSize: 16       # both sizes or neither; neither is the current default:
      queueCapacity: 160       # 2 x processors threads (at least 4), 10 slots per thread

    # The shipped logging listeners, attached globally
    logging:
      level: INFO              # every trace line's level; DEBUG when omitted
      includeContext: false    # true writes the context's toString() into the trace
      includeTimings: true     # durations on transition and action outcome lines
```

> **The `async` block sizes this state machine's pool**, mapping to `withAsyncPool(...)` on the Java `StateMachineDef` (§4.10.1); a block that sizes nothing — `async: {}` — keeps the default sizing. The two sizes are given together or not at all, as the Java forms take them, and `async:` or `logging:` written with no value is refused rather than read as absent, since the block's presence is what it says. The default sizing scales with the processors available to the JVM, because async work mostly waits on I/O and a fixed number is wrong for both a two-vCPU container and a large host. The formula in the comments above is the current choice, not a contract: a pool logs the sizes it was built with, and a host that depends on specific numbers states them. It is per state machine rather than process-wide because the pool's lifecycle is the state machine's: `StateMachine.close()` shuts down a pool the framework built. A host that would rather share one executor across several machines supplies it in Java through `withAsyncExecutor(...)`; there is no YAML spelling for that, since a YAML document cannot name a live object. A definition that declares neither async actions nor an async listener builds no pool, whatever this block says: the block sizes the pool, and the definition's async work is what asks for one. A hot-swapped document's `async` block takes effect at the swap: another size builds a new pool and shuts the old one down, the same size keeps the pool, and a block that sizes nothing - or no block - returns to the default sizing (§2.7.6).

> **The `logging` block attaches the shipped logging listeners; it is not framework logging.** It maps to `withExecutionLogging(...)` in Java, which attaches a state, a transition and an action listener to every owner, writing to the `org.transflux.trace.*` subtree at the level given; every line carries the execution's id (§2.2.4), so one run's lines are joined on it. The framework's own diagnostics never log a payload and are configured through the logging backend alone (§5.2); this block is the host asking for a trace of its own execution, so `includeContext: true` is the host's call to put its own context in its own logs. It stays off by default, and the expected pattern for a flow that wants payloads in only a few places is to leave the global trace context-free and attach a context-logging listener to those owners. Java adds an entity label — `withEntityLabel(Order::getId)` — which YAML has no spelling for, since a document cannot supply a function. The listeners it attaches claim nine ids, `transflux-log-state-entry`, `transflux-log-state-exit`, `transflux-log-transition-start`, `transflux-log-transition-complete`, `transflux-log-transition-error`, `transflux-log-transition-rejected`, `transflux-log-action-start`, `transflux-log-action-complete` and `transflux-log-action-error` (`ExecutionLogging.*_LISTENER_ID` in Java), each declared in place at its own hook, where no other listener may take it.

### 3.9 Expression Language Support

Transflux uses SpEL (Spring Expression Language) wherever a document says `spel:`, in an `input:` or `output:` value starting with `#` or `@`, and wherever the Java DSL takes an `Expression` - written `spel("...")`, a static factory of `org.transflux.core.condition.Expression`. `org.springframework:spring-expression` is optional in `transflux-core`: without it on the classpath, a definition which declares no expression builds and runs, and one which declares an expression is refused at the declaring call. `transflux-yaml` depends on it.

**In a condition, the entity is the evaluation root**, so its properties are written bare: `status == 'READY'`, not `entity.status`. Everything else is a named variable: `#context` (the firing context, possibly `null`), `#transition` (the read-only `Transition`; `#transition.executionId` is `null` at a data trigger's gate and under a query, §2.2.4), and `#entity` — the root again under a name, for the one thing a bare property cannot say, which is passing the whole entity to a method: `@validationService.validate(#entity)`. The other positions bind what their Java counterpart is handed, and nothing more:

| Position | Root | Variables | Result |
| --- | --- | --- | --- |
| a condition, at any of its six positions (§3.6.1) | the entity | `#context` (`null` at a data trigger's gate, §3.3.4), `#transition`, `#entity` | boolean |
| an event trigger's `filter:` (§3.3.3) | the entity | `#event`, `#entity` | boolean |
| `stateResolver:` (§3.2.1) | the entity | `#entity` | the state id |
| `stateApplier:` (§3.2.1) | the entity | — | none: the expression is assigned to |
| an `input:` value (§3.5.2) | the entity | `#entity`, `#context` | the value of the callee's component or property the key names |
| a trigger's `input:` value (§3.3.3) | the entity | `#entity`, and `#event` for an event trigger | the value of the transition context's component or property the key names |
| an `output:` value (§3.5.2) | the callee's context | `#result`, `#context` | the value written into the caller's property the key names |

**An expression is parsed where it is declared**, in either DSL: a malformed one is refused by the def call that declares it — at its line, in a document — rather than at its first evaluation. It is still evaluated only when the position runs.

**A definition is code.** Expressions are evaluated with SpEL's full feature set — type references such as `T(java.time.LocalTime)` included, which the examples below depend on — and every `class:` key instantiates a class by name. Loading a definition from an external source is therefore loading code, and the `DefinitionSource` (§2.6) is a trust boundary the host owns. A type reference resolves through the definition's class loader, whichever thread evaluates it — an async action's or an async listener's pool worker included: in a document, the class loader the YAML loader was given, which `class:` keys load through too (§3.1.5); in Java, the one `withClassLoader(...)` names on `StateMachineDef`, else the thread context class loader current when the definition is built.

**`@name` resolves through a bean resolver.** A bean reference such as `@checkoutService` resolves through the function `withBeanResolver(...)` names on `StateMachineDef` - a Spring host passes `applicationContext::getBean`, any other a `Map::get`. The YAML loader takes one through its builder's `withBeanResolver(...)`, uses it for its own expressions (§3.2.1, §3.5.2) and for a component a document names by `bean:` (§3.1.5), and hands it to the definition it loads, as it does its class loader. Without one, the expression still parses, and fails when it is first evaluated; a name is not checked at build. A `bean:` key is resolved at load instead, so there a missing resolver is an error at its line.

<!-- corpus: expressions -->
```yaml
conditions:
  # Simple field access
  - id: status-ready
    spel: "status == 'READY'"

  # Method calls (with DI integration when available)
  - id: checkout-fulfilled
    spel: "@checkoutService.isCheckoutFulfilled(checkoutUid)"

  # Date/time conditions
  - id: business-hours
    spel: |
      T(java.time.LocalTime).now().isAfter(T(java.time.LocalTime).of(9, 0)) &&
      T(java.time.LocalTime).now().isBefore(T(java.time.LocalTime).of(17, 0))

  # Collection operations
  - id: all-milestones-active
    spel: "milestones.![state].contains('INACTIVE') == false"

  # Conditional logic
  - id: priority-based-validation
    spel: |
      priority > 8 ?
        @validationService.strictValidation(#entity) :
        @validationService.basicValidation(#entity)

# Data-based triggers with SpEL expression evaluation
triggers:
  - id: ready-and-high-priority
    type: data
    condition:
      spel: "status == 'PENDING' && priority > 5"

  - id: pending-and-expedited
    type: data
    condition:
      # Expedite if pending and the entity is marked as expedited; a gate sees no context.
      spel: "status == 'PENDING' && expedited"
```

---

## 4. Java-based Builder DSL Specification

The Java-based builder DSL provides a programmatic, type-safe approach to defining state machines, transitions, and operations. It emphasizes fluent interfaces, compile-time safety, and IDE support.

### 4.1 Reusable Components

A component is declared once on the state-machine definition and referenced by id wherever it is needed. This is the Java counterpart of a YAML library's sections (§3.1.1): the same six kinds, the same namespaces (§2.2.1), and the same rule that what is shared is registered while what is used once may be declared in place.

#### 4.1.1 Registrations

```java
StateMachineDef<Subscription> def = Transflux.defineStateMachine(Subscription.class)

    // Steps — an instance, or a configurer when the step wants compensation or listeners
    .step("prepare-notifications", new PrepareNotificationsStep())
    .step("send-notifications", new SendNotificationsStep())
    .step("charge-card", BillingContext.class, s -> s
        .using(new ChargeCardStep())
        .withCompensation(new RefundCompensation())
        .onError("charge-audit"))                           // a registered listener, by id

    // Operations and choices — declarative, so always a configurer
    .operation("notification-flow", Object.class, op -> op
        .run("prepare-notifications")
        .run("send-notifications"))
    .choice("tier-routing", Object.class, c -> c
        .branch("premium", b -> b
            .condition(spel("customerTier == 'PREMIUM'"))
            .run("notification-flow"))
        .withNoMatchBehavior(NoMatchBehavior.SILENT))

    // Conditions
    .condition("payment-method-valid", new PaymentMethodValidCondition())
    .condition("high-priority", (subscription, context) -> subscription.getPriority() > 8)
    .condition("business-hours", spel("T(java.time.LocalTime).now().hour >= 9"))

    // Triggers — one verb per kind, each a configurer over that kind's def; a manual trigger
    // with no pre-conditions needs no configurer
    .manualTrigger("manual-cancel", t -> t
        .preCondition("support-user-authorized"))
    .manualTrigger("manual-archive")
    .eventTrigger("payment-method-validated-event", ActivationContext.class, t -> t
        .withEventId("PAYMENT_METHOD_VALIDATED")
        .filter(spel("#event.validation == 'CONFIRMED'"))
        .mapping((subscription, event) -> new ActivationContext()))
    .dataTrigger("data-priority-change", ActivationContext.class, t -> t
        .condition(spel("status == 'READY_FOR_ACTIVATION' && priority > 5"))
        .mapping((subscription, none) -> new ActivationContext()))

    // Listeners — one verb per category; an instance, or a configurer for withAsync
    .stateListener("subscription-activated", l -> l
        .using(new SubscriptionActivatedListener())
        .withAsync())
    .transitionListener("audit-start", new TransitionStartListener())
    .actionListener("charge-audit", BillingContext.class, new ChargeAuditListener());
```

Every kind has a typed form taking the context class the component was written against. A step, operation, choice, condition, manual trigger or listener registered without one is registered against `Object` and attaches anywhere. An event or data trigger builds the context of the transition it fires, so one registered without a context attaches only where the transition declares none, and one attached to a typed transition is registered for that context or a subtype of it (§2.2.8).

**Every position that accepts a host executable is contravariant in the entity type.** A `Step`, `Condition`, `Compensation`, the `BiPredicate` / `Predicate` condition forms, the three listener interfaces, and `StateResolver` / `StateApplier` are all taken as `? super T` — on these registrations, on the inline `ActionSequence` forms, and on `using(...)`, `withCompensation(...)` and the listener hooks. So one component written against an interface that several entity types share registers on a machine for each of them, as the same instance, rather than having to be a generic class. Each is also taken as `? super C` - a step in place, at `using(...)` and at the typed registrations, a compensation at `withCompensation(...)` and `forException(...)`, a condition and both predicate forms at every condition position and at the typed registrations, a transition or action listener at its hooks, at `using(...)` and at the typed registrations - so one written against an interface the context implements, or `Object`, is used as it is; the def or position it sits on still declares the context it runs against, and that declaration is what the build checks. The global hooks take `Object`, and a data trigger's gate and an event trigger's filter see no context. Nothing about how a call site is written changes, because an implicitly-typed lambda infers `T` and `C` from a `? super` target exactly as it did from the bare type.

#### 4.1.2 References

```java
def.state("draft", s -> s
        .onExit("subscription-deactivated"))                // a registered state listener
    .transition("draft-to-active", "draft", "active", ActivationContext.class, t -> t
        .preCondition("checkout-fulfilled")
        .preCondition("business-hours")
        .postCondition("milestones-activated")
        .trigger("payment-method-validated-event")       // a registered trigger
        .trigger("data-priority-change")
        .onStart("audit-start")                             // a registered transition listener
        .onComplete("audit-complete")
        .run("prepare-event-actor")
        .run("charge-card", new BillingFromActivationMapper())  // a registered action, its context built at the call
        .run("notification-flow"));
```

Attaching by id claims nothing, so the same trigger or listener may be attached any number of times (§2.2.8, §2.2.10): `trigger("manual-cancel")` on two transitions is one trigger reported with both, and the one-argument `onStart(id)` — beside the two-argument form that declares a listener in place — attaches a registered listener; a listener declared in place is referenced by nothing. The state-machine-wide hooks take the same one-argument form (`onAnyTransitionStart("audit-start")`). The build checks a registered trigger's or listener's context type against every owner it is attached to, exactly as it checks a typed step against its call sites (§4.5.2) - except an event or data trigger's, which is checked the other way round, since it builds the context rather than receiving it (§2.2.8).

**Sharing across state machines** is a component library (§4.1.3).

#### 4.1.3 Component Libraries

A library is a bundle of components declared once and used by several state machines; YAML has it through imports (§3.1.4). On the Java side it is a method which takes the definition and registers into it, attached with `include(...)`. It covers every kind of component, because it is the DSL itself, and it serves a YAML root as well: the loader returns a definition that is not built yet, and ids resolve at build.

```java
final class EscrowComponents {
    static <T extends Escrowed> void register(StateMachineDef<T> def) {
        def.step("reserve-escrow", EscrowContext.class, new ReserveEscrow())
           .operation("fund-escrow", EscrowContext.class, op -> op.run("reserve-escrow").run("capture-funds"));
    }
}

// Java DSL
Transflux.defineStateMachine(Offer.class)
    .include(EscrowComponents::register)
    .include(DisputeComponents::register)
    // ... the state machine, referencing the libraries' components by id
    .build();

// a YAML root referencing ids a Java library registers
loader.load("offer.transflux.yml", Offer.class)
    .include(EscrowComponents::register)
    .build();
```

`include(...)` only applies the library to the definition, so the chain stays unbroken. In a dependency-injected application the library is an object with its collaborators injected, and `register` an instance method.

### 4.2 Core API Structure

#### 4.2.1 StateMachine Definition

Every DSL method takes a `String` id. Ids referenced from more than one call site are worth naming once, which a constant holder does without the framework needing to know about it:

```java
final class SubState {
    static final String TRIAL = "trial";
    static final String ACTIVE = "active";
    static final String SUSPENDED = "suspended";
    static final String CANCELLED = "cancelled";
    static final String EXPIRED = "expired";
}

final class SubTransition {
    static final String TRIAL_TO_ACTIVE = "trial-to-active";
    static final String ACTIVE_TO_SUSPENDED = "active-to-suspended";
    static final String ACTIVE_TO_EXPIRED = "active-to-expired";
    static final String SUSPENDED_TO_CANCELLED = "suspended-to-cancelled";
}

StateMachine<Subscription> subscriptionStateMachine = Transflux.defineStateMachine(Subscription.class)
    .withId("subscription-state-machine")
    .withVersion("1.0.0")             // both optional, and reported by the built StateMachine

    // State resolver — read the current state
    .withStateResolver(entity -> entity.getStatus().name())
    // Alternative: an instance of a dedicated StateResolver<Subscription>
    //   .withStateResolver(new SubscriptionStateResolver())

    // State applier — finalize the transition by writing the new state
    .withStateApplier((entity, newState) -> entity.setStatus(Status.valueOf(newState)))
    // Alternative: an instance of a dedicated StateApplier<Subscription>
    //   .withStateApplier(new SubscriptionStateApplier())

    // Define states.
    .state(SubState.TRIAL)
    .state(SubState.ACTIVE)
    .state(SubState.SUSPENDED)
    .state(SubState.CANCELLED)
    .state(SubState.EXPIRED)

    // Define transitions: id, source state, target state.
    .transition(SubTransition.TRIAL_TO_ACTIVE, SubState.TRIAL, SubState.ACTIVE, t -> {})
    .transition(SubTransition.ACTIVE_TO_SUSPENDED, SubState.ACTIVE, SubState.SUSPENDED, t -> {})
    .transition(SubTransition.ACTIVE_TO_EXPIRED, SubState.ACTIVE, SubState.EXPIRED, t -> {})
    .transition(SubTransition.SUSPENDED_TO_CANCELLED, SubState.SUSPENDED, SubState.CANCELLED, t -> {})

    .build();

// Host-side firing takes the same ids.
TransitionResult<Subscription> result = subscriptionStateMachine
    .entity(subscription)
    .execute(SubTransition.TRIAL_TO_ACTIVE, context);
```

Constants are a host convenience and nothing more — the framework sees strings either way. Use them where an id is referenced repeatedly; write the literal for one-off ids that have no other reference.

**Idiomatic enum-state resolver/applier pairing.** A host whose entity stores its state as an enum, and whose state ids are that enum's constant names, converts to and from `name()` directly:

```java
enum SubscriptionStatus { TRIAL, ACTIVE, SUSPENDED, CANCELLED, EXPIRED }

.withStateResolver(s -> s.getStatus().name())
.withStateApplier((s, newState) -> s.setStatus(SubscriptionStatus.valueOf(newState)))
```

Two lines, honest about where the bidirectional binding lives. The framework intentionally ships no sugar around this — the host owns how state is stored, and the explicit `.name()` / `.valueOf(...)` pair surfaces that decision at the SM definition rather than hiding it behind a typed shortcut.

#### 4.2.2 Advanced State Configuration

```java
StateMachine<Subscription> stateMachine = Transflux.defineStateMachine(Subscription.class)
    
    .state("active", s -> s

        // State entry/exit listeners. Every listener carries an id (§2.2.1); the body is
        // supplied as an instance, or through a configurer that can also declare withAsync.
        .onEntry("audit-activated", new SubscriptionActivatedListener())
        .onEntry("notify-activated", (subscription, context, change) ->
            notifier.send(subscription, "subscription-activated"))
        .onExit("audit-deactivated", l -> l
            .using(new SubscriptionDeactivatedListener())))

    .build();
```

The lambda form shows the shape of the contract: a listener receives the entity, the firing context
as `Object`, and a `StateChange` carrying the phase, the state being entered or left, and a
read-only view of the responsible transition. See §2.2.10 for the observational-failure and
ordering rules.

### 4.3 Transition Configuration

A transition is declared on the state machine by its id, its source state - or a list of them,
`List.of("active", "suspended")` - and its target state, and configured inside its own configurer. The context type is pre-bound in `transition(...)` as
shown, and a firing must supply a non-null instance of it: `transitionTo`, `execute` and `fire` throw on a
missing or mismatched context, while an event or data trigger builds the context itself through its
mapping (§2.2.8). Omitting the type defaults the transition to `Object`, which accepts
any firing context, `null` included; `Void` accepts `null` only. Both states must be declared, in
either order, by the time the state machine is built.

```java
.transition("trial-to-active", "trial", "active", SubscriptionContext.class, t -> t

    // Operation
    .step("activate", new ActivateSubscriptionStep())

    // Pre/post conditions
    .preCondition("payment-method-valid", new PaymentMethodValidCondition())
    .preCondition("billing-ready", this::billingReady)
    .postCondition("features-activated", new SubscriptionFeaturesActivatedCondition())

    // Triggers
    .manualTrigger("manual-activate")
    .eventTrigger("payment-confirmed", et -> et
        .withEventId("PAYMENT_CONFIRMED")
        .mapping((subscription, event) -> new SubscriptionContext(subscription.getId())))
    .eventTrigger("payment-filtered", et -> et
        .withEventId("PAYMENT_CONFIRMED")
        .filter(spel("#event.validation == 'CONFIRMED'"))
        .mapping(new SubscriptionContextFromPayment()))
    .dataTrigger("ready-for-activation", dt -> dt
        .condition("subscription-activated", new SubscriptionActivatedCondition())
        .mapping((subscription, none) -> new SubscriptionContext(subscription.getId())))

    // Listeners. Complete and error partition the outcomes — exactly one of the two
    // follows every start notification.
    .onStart("audit-start", new TransitionStartListener())
    .onComplete("audit-complete", new TransitionCompleteListener())
    .onError("audit-failure", el -> el
        .using(new TransitionErrorListener())))
```

Every condition declared in place takes an id beside its body, which names it in diagnostics.
Nothing references it, so the id is unique only within its list; an expression may omit it and is
then named by its text (§2.2.1).

### 4.4 Action Definitions

#### 4.4.1 Imperative Actions (Steps)

```java
public class ActivateSubscriptionStep
        implements Step<Subscription, SubscriptionContext> {

    @Inject private BillingService billingService;
    @Inject private SubscriptionFeaturesService featuresService;

    @Override
    public void execute(Subscription subscription, SubscriptionContext context,
                        Transition transition) {
        validateSubscription(subscription.getId());
        context.setChargeId(billingService.charge(subscription.getId()));

        // Results flow back through the context (see §2.1.5)
        context.setActivatedAt(Instant.now());
        context.setSubscriptionStatus(SubscriptionStatus.ACTIVE);
    }

    // Optional: the rollback for this action's own effects (§2.2.11)
    @Override
    public Compensation<Subscription, SubscriptionContext> getCompensation(
            Subscription subscription, SubscriptionContext context) {
        return (s, ctx, failure) -> billingService.reverse(ctx.getChargeId());
    }
}

// The step is declared inside the transition's configurer, after the registered actions it
// follows - the order of the body is the order they run in.
.transition("trial-active", "trial", "active", SubscriptionContext.class, t -> t
    .run("prepare-billing-actor")
    .run("validate-payment-method")
    .step("activate-subscription", new ActivateSubscriptionStep()))
```

> A step is a leaf: it does its work and returns, and running other actions is the definition's job, not the body's (§2.2.6). Any action may be declared directly on a transition, in any form, so there is no wrapper to author when the unit of work is a single Java body — nor when it is several, since a transition's body is an ordered list. Work nothing waits for is declared beside the body, as the transition's async actions (§4.5.3): they start once the transition has committed.

#### 4.4.2 Declarative Actions (Operations)

```java
// t is the TransitionDef inside its transition(...) configurer (§4.3)
t.operation("complex-subscription-activation", c -> c

    // Reference an action registered elsewhere...
    .run("prepare-billing-actor")

    // ...or declare one inline, here
    .step("validate-payment-method", new ValidatePaymentMethodStep())

    // ...or declare a whole nested sequence in place, when a group belongs to one call
    // site. It is an operation like any other: it can carry its own compensation, and it
    // unwinds as a unit. Nothing can reference it, or anything declared inside it.
    .operation("provisioning", inner -> inner
        .run("allocate-quota")
        .step("open-tenant", new OpenTenantStep()))

    // Multi-branch choice. Every branch condition carries an id of its own, which is
    // what names it in diagnostics; only an expression may omit it, named by its text.
    .choice("subscription-tier-routing", cs -> cs
        .branch("premium-tier", b -> b
            .condition("is-premium", new PremiumTierPredicate())
            .step("premium-tier-processing", new PremiumTierStep())
            .run("vip-notification")

            // A branch is a sequence, so it holds everything a container's member list
            // does — a choice included, which is how routing nests
            .choice("premium-region-routing", inner -> inner
                .branch("eu", ib -> ib
                    .condition("is-eu", r -> "EU".equals(r.getRegion()))
                    .run("eu-provisioning"))
                .defaultBranch(d -> d.run("global-provisioning"))))

        .branch("standard-tier", b -> b
            .condition("is-standard", s -> "STANDARD".equals(s.getTier()) && s.getPriority() >= 5)
            .step("standard-tier-processing", new StandardTierStep()))

        .branch("enterprise-customer", b -> b
            .condition("is-enterprise", new EnterpriseCustomerPredicate())
            .step("enterprise-processing", new EnterpriseProcessingStep())
            .run("account-manager-notification"))

        .defaultBranch(d -> d
            .step("basic-processing", new BasicProcessingStep())
            .run("standard-notification")))

    .step("finalize", new FinalizeSubscriptionActivationStep())

    // Error handling: a route for the one failure worth treating specially, and an
    // unconditional fallback for everything else. The fallback is a property of the
    // action, so where it sits in the chain does not matter.
    .forException(RecoverableException.class, new RecoverableCompensation())
    .withCompensation(new GeneralCompensation()));

// Work nothing waits for sits beside the body, as the transition's async actions (§4.5.3)
t.asyncActions(tail -> tail
    .run("async-notifications")
    .run("external-integrations", (sub, ctx) -> new NotificationContext(sub.getId()))
    .step("emit-activation-metric", (sub, ctx, view) -> metrics.record(sub.getId()))
    .operation("reconciliation-sweep", sweep -> sweep
        .run("refresh-projections")
        .run("emit-audit-record")));
```

> **An operation is always synchronous.** Its members run in order and it waits for each. Work nothing waits for is the transition's async actions, which take the same grammar and start once the transition has committed (§4.5.3).

> **One verb per authored form.** A **reference** is `run(...)`, in three call shapes — bare, with a `ContextMapper` (a lambda or a class), or with a mapping function and its write-back. A **declaration** brings a new action into existence at that position and names the form it is being given: `step` / `operation` / `choice`. A declaration runs against the enclosing context; an action that needs one of its own is registered and referenced (§4.5.2.1). The declaring verbs cannot collapse into one, because `Consumer<StepDef<T, C>>` and `Consumer<OperationDef<T, C>>` erase to the same signature. The whole family is declared once, on `ActionSequence<T, C, SELF>` (§2.2.5.1), so every position that holds a member list carries all of it.

#### 4.4.3 Choices

Branches are evaluated in declaration order; the first branch whose condition matches is executed. If no branch matches and a `defaultBranch()` is defined, it runs; otherwise the choice's behavior is controlled by `.withNoMatchBehavior(NoMatchBehavior)` — `WARN` (default; log + complete without dispatching inner actions), `SILENT` (complete without logging, suiting the guard pattern), or `ERROR` (fail the transition). See §3.4.3 for full semantics — the Java API mirrors them exactly.

**A choice is an action, so it occupies every position an action can.** It is a member of any sequence — a container's list, a transition's body, and a branch or default branch of another choice — and it registers at state-machine level under `choice(id, [Class<C>,] cfg)`, sharing one id namespace with steps, operations and conditions. A registered choice is reached by `run(...)` like any other action, since a reference says nothing about the form of what it names.

**A branch adds no segment to a qualified path**, so the actions declared in place in all branches of one choice share one parent, and an id may not repeat across them (§4.5.2.5). A step several branches run is registered, and each of them references it.

#### 4.4.4 Loops

`repeatWhile(...)` on the def of a step, an operation or a choice makes the action a loop (§2.2.5.2), and `withMaxIterations(n)` is its optional guard. `repeatWhile` takes the forms a branch's `condition(...)` does — a registered condition's id, or an id with a `Condition`, a `BiPredicate`, a `Predicate` or an `Expression` — and `repeatWhile(spel(...))` declares an expression named by its text. A loop condition declared in place claims nothing beyond its action, so its id may equal a registered one. Java cannot spell `while`, hence the name; YAML writes `while:` (§3.4.4).

```java
.operation("release-milestones", op -> op
    .repeatWhile("has-unreleased-milestone")
    .step("release-next", new ReleaseNextMilestone()))
```

**Retry is a loop.** The step handles its own exceptions: a retryable one is logged and swallowed, any other propagates and fails the transition. It repeats while it has not succeeded, and the limit does the failing. A compensation is captured per attempt and every one of them runs on a later failure, so it has to be idempotent: here, a refund keyed by the charge id the context holds, which does nothing when no charge was made or it was already refunded.

```java
// ChargeCard sets ctx.charged() once a charge goes through. A gateway timeout is logged and
// swallowed, which leaves it false; any other failure propagates.
.step("charge-card", s -> s
    .using(new ChargeCard())
    .repeatWhile("not-charged", (order, ctx) -> !ctx.charged())
    .withMaxIterations(3))                 // still not charged after 3 attempts: the transition fails
```

### 4.5 Context Usage in Transitions

#### 4.5.1 Context Data

The host is responsible for populating context before execution and reading results after completion. There is no `.input(...)` builder method — all data flows through the context.

```java
// The transition declares its context type and operation inside its configurer
.transition("trial-active", "trial", "active", SubscriptionContext.class, t -> t
    .step("activate-subscription", new ActivateSubscriptionStep()))

// Application usage
public void activateSubscription(Subscription entity) {
    // Populate context before execution
    SubscriptionContext context = new SubscriptionContext();
    context.setSubscriptionId(entity.getId());
    context.setPaymentMethodId(entity.getPaymentMethodId());
    context.setActivatedBy("SYSTEM");

    // Execute transition with context
    TransitionResult<Subscription> result = stateMachine
        .entity(entity)
        .transitionTo("active", context);

    // Read results from context after execution
    if (result.success()) {
        entity.setActivatedTimestamp(context.getActivatedAt());
        entity.setSubscriptionStatus(context.getSubscriptionResult().getStatus());
    }
}
```

#### 4.5.2 Nested Actions and Call-Site Context Mapping

A container's member is an action, in any of the three authoring forms; nesting is recursive and every position obeys the same call-site grammar.

Context mapping is a **call-site** property, not a callee property. A reusable child action declares only the context type it needs (e.g., `Step<T, PaymentCtx>`); each caller is responsible for projecting its own context onto that type. One child + N callers + N small mappings — not one child preconfigured with N caller-specific mappers. This keeps reusable components callee-agnostic; a mapping several call sites share is a `ContextMapper` class instantiated at each.

##### 4.5.2.1 Definition Surface

Every by-id reference takes the same grammar, at every position that holds a member list:

| Form | Member |
|---|---|
| Pass-through | `.run("id")` |
| A mapping that writes nothing back | `.run("id", (entity, c) -> child)` |
| A `ContextMapper` class, shared between call sites | `.run("id", new ChildFromParent())` |
| A mapping with a write-back | `.run("id", (entity, c) -> child, (c, child) -> c.setResult(child.result()))` |

The second and third rows are one overload, `run(String, ContextMapper<? super T, ? super C, ?>)`: a lambda is a `ContextMapper` that leaves `mapFrom` alone. The last is `run(String, BiFunction, BiConsumer)` - the two functions are written at the call, and nothing has to be a class for its results to reach the caller. A mapping receives the entity as well as the caller's context, so a permission check reads the organization off the offer, and a mapping or a class written against a supertype of either is used as it is.

An inline *declaration* (`.step("id", step)`, `.operation("id", configurer)`, `.choice("id", configurer)`) runs against the container's `C` and needs no boundary mapping. A step - an instance, or the one `using(...)` names - may be written against `C` or a supertype of it, `Step<? super T, ? super C>`, and is handed the container's context as it is. An action that needs a context of its own is registered with it and reached through a by-id reference, mapped where `C` does not fit.

The `ContextMapper<T, P, N>` interface:

```java
public interface ContextMapper<T, P, N> {
    N mapTo(T entity, P context);                     // caller → callee (input)
    default void mapFrom(P context, N result) {}      // callee → caller (output); default no-op
}
```

`mapFrom` defaults to a no-op, so a mapping that writes nothing back is just a lambda supplying `mapTo`. Where the caller has no context - a `Void` transition - `mapTo` receives `null` and builds the callee's context from the entity alone.

##### 4.5.2.2 Mapping

Nothing about a mapping is registered or named: an argument list is written at the call that passes it, and a mapper class is shared by instantiating it at each call site. Every action receives the entity and one typed object, so parameters, the caller's context, or both are fields of that one object:

| The action needs | Its type | Call site |
| --- | --- | --- |
| The entity only | any, `Object` included | `run("x")` |
| The flow's context | an interface the context implements | `run("x")` |
| Parameters only | `PermissionCheck(organization, person, permission)` | `run("check-permission", (offer, c) -> new PermissionCheck(...))` |
| The context and parameters | `NotifyInput(template, NotificationData data)` | `run("notify", (offer, c) -> new NotifyInput("offer-funded", c))` |
| A context of its own, with results | `EscrowContext` | `run("fund-escrow", to, from)` |

**Results.** The write-back is the general way: a reusable operation has a context of its own, which its steps fill, and its caller decides what to copy back. Where a write-back is too much — a single step returning one value — the callee's object can carry a sink the caller's context owns:

```java
.run("find-permitted-orgs", (offer, c) ->
    new PermissionQuery(c.actor(), c.candidateOrgs(), FUND_OFFER, c::setPermittedOrgs))
```

A plain yes/no check needs none of this: it is a pre-condition, a predicate or an expression calling the service with its arguments.

A mapping's types are erased, so what it produces is checked at each dispatch: a mapping producing `null` or the wrong type for a callee that declared a context fails the enclosing transition with `TransfluxContextException`, before the callee starts.

##### 4.5.2.3 Worked Example — One Child, N Callers

A reusable `charge-card` action knows only `PaymentCtx`. Three parent flows each have their own context shape, and each builds the child's at its own call:

```java
sm.step("charge-card", PaymentCtx.class, new ChargeCardStep());

// Three call sites in three different containers — the child has no knowledge of any of them:
orderOperation .run("charge-card", (sub, o) -> new PaymentCtx(o.total(), o.currency()));
refundOperation.run("charge-card", (sub, r) -> new PaymentCtx(r.amount().negate(), r.currency()));
subscrOperation.run("charge-card", (sub, s) -> new PaymentCtx(s.nextCharge(), s.currency()));
```

One verb covers every reference, so the call is written the same whichever form the callee was authored in — the call sites above would be unchanged if `charge-card` were a declarative container instead of a step:

```java
sm.step("validate-address", AddressCtx.class, new ValidateAddressStep());

orderOperation.run("validate-address", (sub, o) -> o.shippingAddress());
```

##### 4.5.2.4 Build-Time Type Compatibility

For every by-id reference declared inside a container - including inside a choice's branches - the build pipeline checks:

- **Pass-through (no mapping):** the called member's required context type must be assignable from the caller's context type (`memberCtx.isAssignableFrom(callerCtx)`; `Object`-typed members always pass through). Otherwise a `TransfluxValidationException` is raised at `build()` time with a message pointing the user to supply a mapper.
- **A mapping at the call (a lambda, a class, or the two functions):** type-checked at the source where it is written (Java compile-time generics); what it produces is checked against the callee's declared context at each dispatch.

##### 4.5.2.5 Identity and Uniqueness

A registered action - a step, an operation or a choice registered on the state machine - has an id unique **across the state machine**, in the one namespace registered actions share with registered conditions. The same instance registered under the same id twice is one registration, provided both declare the same context type (none counting as `Object`): a second registration may not re-type the first. A registered action is what `run` reaches, and the only thing it reaches.

An action declared in place (`op.step("foo", new FooStep())` and friends) is **referenced by nothing**. Its id is a segment of its qualified path (§4.5.2.6), and the path is what names it - in `executedPath()`, in an action listener's payload, on a compensation and in a log line. So the id has to be unique only among the actions sharing its parent:

- the members of one operation, or of one transition's body;
- the members of *all* branches of one choice together, since a branch adds no segment;
- a transition's body together with its async actions, since the paths of both start at the root.

Within those it may also not equal an id a `run` there names, as the two would report the same path. Everywhere else the id is free: two operations may each declare a `validate` step, and a declaration may share its id with a registered step or condition (which a `run` elsewhere still names, since a reference never reaches a declaration). Both rules are checked at the call that declares, so a YAML document reports them on the line which wrote them.

A condition declared in place follows the same idea. Nothing references it either, so its id claims nothing beyond the list it sits in - one transition's pre-conditions, its post-conditions, one trigger's conditions - and is unique there; a rejection names it by that id, its role and its transition. An expression-based one may omit its id, and is then named by its text (§2.2.1).

A group used in several places, or one which needs a context of its own, is registered and reached through `run`. Promoting a declaration to a registration (or the reverse) touches nothing else in the definition, since nothing referenced the declaration before; the path the action reports changes only in case its id does.

External addressability - an id used as a lookup key or any other handle from outside the definition - applies only to registered components.

##### 4.5.2.6 Result Reporting

`TransitionResult.executedPath()` and `compensatedPath()` (see §2.1.4) report nested invocations as **qualified paths** of the form `parent-id/child-id`, recursively for deeper nesting. Top-level entries appear under their bare id.

Every action records its own entry — its id, qualified by any enclosing action ids — **before** it runs, so the entry precedes any sub-entries it produces and an action that throws is still on the list. Every operation and choice qualifies its members underneath itself, so the reported tree matches the tree that actually ran at every level. A step appears as a single entry per invocation; an action with a loop records one per iteration, and one when it runs zero times (§2.2.5.2).

The qualified form preserves the structural distinction between an entry that ran at the top level and one that ran nested, even when the same id is reused across parents; for an action declared in place it is the only name there is (§4.5.2.5). The same encoding applies whether the action is a member of a container, of a branch, or of the transition's body itself. Because any action may declare a compensation, `compensatedPath()` carries the same kind of entries as `executedPath()`.

##### 4.5.2.7 Failure and Compensation

A nested operation's failure surfaces as if it were a member failure of the enclosing parent at that position; the parent's error-handling and compensation rules apply. Mapper failures are attributed to the side of the boundary the parent owns:

- **`mapTo` failure** (parent → child) is a **parent failure**. The child never starts, no child member ids are recorded for this position, and no compensation is captured for it.
- **`mapFrom` failure** (child → parent) is also a **parent failure** — the boundary belongs to the parent — and the parent's error-handling kicks in as if the parent itself raised the writeback failure. The child's own completion stands: it ran, it is on the executed path, and any listener attached to it saw a completion rather than an error. Its **compensation still runs**, though, and for the ordinary reason: a compensation is captured before its action executes (§2.4 step 5) and the enclosing transition drains the whole stack on any failure, whatever had completed by then. "The child succeeded" and "the child is compensated" are not in tension — that is what rollback means.

The same attribution applies to every form of mapping, a lambda, a class and the two functions alike.

Compensations registered by a *synchronously-executed* nested operation are pushed onto the **enclosing parent's** LIFO compensation stack as the child runs. When the parent unwinds, child compensations interleave correctly with sibling steps — there is one stack per synchronous execution path, not one per nesting level.

An **async action** is a different story: each top-level member of a transition's async actions owns its own LIFO compensation stack, independent of the transition's and of the other members'. That stack accumulates compensations from the member and from anything nested below it; on failure, only it unwinds. The transition has committed by then, so nothing about an async action reaches `TransitionResult`; see §4.5.3.1.

##### 4.5.2.8 Void-Context Caller

A transition with `Void` context (or a container typed `<T, Void>`) cannot pass-through to any member that declares a context of its own; a member registered under `Object.class` still passes through, and receives `null` (§2.2.7). A mapping builds such a member's context from the entity alone - `mapTo` receives the entity and `null` - which is how a `Void` transition reaches an action registered against a context of its own.

#### 4.5.3 A Transition's Async Actions

A transition holds two member lists: its body, which it runs and waits for, and its async actions, which nothing waits for. The second is declared with `asyncActions(...)` in Java and `asyncActions:` in YAML (§3.3.1), and takes the whole member grammar of §2.2.5.1 — a reference, or a step, an operation or a choice declared in place. It exists on a transition only: an operation is always synchronous.

```java
.transition("fund", "accepted", "funded", FundingContext.class, t -> t
    .run("reserve-escrow")
    .step("capture-funds", new CaptureFunds())
    .asyncActions(tail -> tail
        .run("notify", (offer, c) -> new NotifyInput("offer-funded", c))
        .step("mirror-ledger-entry", new MirrorLedgerEntry())))
```

##### 4.5.3.1 When and How They Run

- **Last, and only for a success.** The async actions are submitted as the last thing before control returns to the host: after the post-conditions, the state commit and the transition's listeners — synchronous ones run, async ones submitted (§2.4 step 9). A transition that is rejected or fails starts none of them, so nothing is told a transition happened until it has.
- **One worker, in order.** They are handed to the state machine's executor as one task, which runs them in declaration order. No two of them run beside each other, and none runs beside the transition's synchronous listeners.
- **Each its own unit.** A member that fails is logged, its own compensations roll back in LIFO order, each routed against that member's failure (§2.2.11), and the next member still runs: a failed e-mail does not cost the audit write. An `Error` other than a `VirtualMachineError` is contained the same way. Work that must succeed or fail as a whole is one `operation` declared as a single member.
- **Off the result.** `TransitionResult` is unchanged by them: they appear on neither `executedPath()` nor `compensatedPath()`, and their failures never reach the caller. A host observes them through action listeners (§2.2.10), which fire for them as for any action, each member's path its own (`notify`, `group/inner`), and joins them to the transition on the execution id their `Transition` carries, the transition's own (§2.2.4).
- **Not lost when the executor refuses.** When the executor refuses the task — a full queue, or a state machine that has been closed — it runs on the submitting thread before the transition returns, so saturation shows as back-pressure on the host's call. A refusal is one the executor signals by throwing; a host-supplied executor whose own rejection handler discards work silently discards this task too, and the framework cannot see it.
- **They may not drive the state machine** whose transition submitted them, for any entity (§2.1.3); another state machine is unaffected.

A definition that declares async actions has an executor built for it (§2.7.6).

##### 4.5.3.2 Their Context

Each top-level member's context is produced on the submitting thread, before the transition returns. The host owns the context type, so Transflux imposes no concurrency model on it: two opt-in paths give a member a context of its own, and a documented fallback covers the rest.

1. **A call-site mapper** on a `run` member produces a distinctly shaped context — a notification that needs only an order id and an e-mail address, say — in the call-site grammar any other reference uses (§4.5.2.1). Its `mapTo` runs on the submitting thread, so a mapper takes precedence over `ForkableContext`: there is nothing left to fork. **Nothing is written back**, because nothing waits to take a write-back: `run(id, to, from)` is refused at such a member, where it is written, and a mapper that overrides `mapFrom` is accepted and has no effect there; the framework cannot tell such a mapper from a proxy that merely appears to override it (a JDK dynamic proxy declares every interface method, defaults included), so rejecting one would fail builds over the host container's implementation details. The YAML loader refuses an `output:` on a top-level member at its line (§3.5.2). A member nested inside an async operation writes back into that operation as usual.
2. **`ForkableContext`.** A context implementing it gives each member a copy of its own:

   ```java
   public interface ForkableContext<C> {
       C fork();   // an isolated context for one piece of async work
   }
   ```

   `fork()` is called once per member, so the members' copies are independent of each other as well as of the host's. The host owns the copy strategy — deep, shallow, copy-on-write, or whatever suits the context. Transflux does not deep-copy reflectively: lazy proxies, transient fields, captured singletons and framework-managed handles make an implicit copy a worse default than an explicit one. A convenience adapter copying through a JSON round-trip is **not shipped**: it needs a databinder that is not a dependency, and a host that wants one writes it in a few lines against the mapper it already configures. The same interface isolates an async listener's notification (§2.2.10).
3. **Otherwise the member shares the transition's context** with the host, which goes on using it once the transition returns. That is legitimate for work that only reads — notifications and audit writes mostly do.

The third is reported at definition time as a **warning** (not an error) per top-level member — one may be mapped and its neighbour not — naming the transition and the action. It is not emitted for a mapped member, a `Void` context, or a context type implementing `ForkableContext`. Where the transition declares no context type, and its context is therefore `Object`, nothing can be established about the runtime object, and the warning says so with a message of its own naming the three ways out: declare a context type, implement `ForkableContext`, or register the action and map at a `run` call site. A host that shares on purpose silences either through logging configuration.

Host code that cannot produce a member's context — a `mapTo` or a `fork()` that throws, or a mapper producing `null` or the wrong type for a callee that declared its context — leaves that member unstarted, with a warning; the transition has committed, so nothing is rolled back, and the other members still run.

**Memory model.** Every write the transition made before the submission is visible to the members; that rests on the executor submission's happens-before edge, and it is the only synchronisation in the design. Writes the host makes afterwards are not synchronised with the members, and the members' writes are not synchronised back. Both hold by construction rather than by promise: everything a member reads — its context, its own execution view, the bound records it runs — is produced before the submission or immutable for the life of the state machine. With `ForkableContext` the host's `fork()` is responsible for the copy being self-consistent. The **entity** is shared in every mode (§2.1.2).
##### 4.5.3.3 Their Ids

The async actions reference registrations, as the body does. What they declare in place shares its parent with what the body declares (§4.5.2.5): the paths of both start at the root, so an id may not repeat between the two, and a `run` in one may not name an id the other declares in place. Their build messages name them `async actions of transition 'id'`.

### 4.6 Writing a Step

#### 4.6.1 The Contract

Steps are entity-aware and receive `(entity, context, transition)`. The optional `getCompensation` is captured before `execute` runs and receives the same references it will see:

```java
public class PrepareEventActorStep
        implements Step<Subscription, ActivationContext> {
    
    @Inject private EventActorService eventActorService;
    
    @Override
    public void execute(Subscription subscription, ActivationContext context,
                        Transition transition) {
        EventActor eventActor = eventActorService.createEventActor(
            subscription.getId(), "SYSTEM");
        context.setEventActor(eventActor);
    }
    
    @Override
    public Compensation<Subscription, ActivationContext> getCompensation(
            Subscription subscription, ActivationContext context) {
        return (entity, ctx, failure) -> eventActorService.removeEventActor(
            ctx.getEventActor().getId());
    }
}

public class ValidatePrerequisitesStep
        implements Step<Subscription, ActivationContext> {
    
    @Override
    public void execute(Subscription subscription, ActivationContext context,
                        Transition transition) {
        boolean isValid = performValidation(subscription, context);
        context.setValidationResult(isValid);
        context.setValidatedAt(Instant.now());
    }
}
```

#### 4.6.2 Configuring a Step

```java
operation("complex-operation", c -> c
    // A compensation declared on the def; a lambda is a compensation too
    .step("validate-prerequisites", s -> s
        .using(new ValidatePrerequisitesStep())
        .withCompensation(new ValidationCompensation()))

    // The same, plus rollbacks for the failures worth telling apart
    .step("charge-card", s -> s
        .using(new ChargeCardStep())
        .withCompensation(new RefundCompensation())
        .forException(GatewayTimeoutException.class, new ReconcileLaterCompensation())
        .forException(CardDeclinedException.class, new BlacklistCardCompensation())));
```

Which reads: normally refund, on a gateway timeout reconcile later instead, and on a decline blacklist the card - `BlacklistCardCompensation` receives the failure and refunds instead when the decline is not permanent. Routes are tried in declaration order and only one of them runs, per §2.2.11.

The declaration is available on any action's def, in any authoring form, and is what an operation and a choice use — neither has a Java body to override `getCompensation` on:

```java
operation("charge-and-ship", c -> c
    .withCompensation((order, ctx, failure) -> auditService.recordRollback(order.getId()))
    .run("charge-card")
    .run("reserve-stock"));
```

### 4.7 Conditions and Validators

#### 4.7.1 Condition Definition

```java
@Component
public class CheckoutFulfilledCondition implements Condition<Subscription, Object> {
    
    @Inject private CheckoutService checkoutService;
    
    @Override
    public boolean test(Subscription subscription, Object context, Transition transition) {
        return checkoutService.isCheckoutFulfilled(subscription.getCheckoutUid());
    }
}

@Component
public class MilestonesActivatedCondition implements Condition<Subscription, Object> {
    
    @Inject private MilestonesService milestonesService;
    
    @Override
    public boolean test(Subscription subscription, Object context, Transition transition) {
        return milestonesService.getMilestones(subscription.getId())
            .stream()
            .allMatch(m -> m.getState() == MilestoneState.ACTIVE);
    }
}

// Everything below is written inside a transition's configurer (§4.3); t is the TransitionDef.

// Reference to a registered condition
t.preCondition("checkout-fulfilled");

// Instance — a full Condition<T, C>
t.postCondition("milestones-activated", new MilestonesActivatedCondition());

// Predicate — a lambda, or a class implementing Predicate<T> / BiPredicate<T, C>
t.preCondition("checkout-fulfilled-inline",
        s -> checkoutService.isCheckoutFulfilled(s.getCheckoutUid()))
    .preCondition("payment-method-valid", new PaymentMethodValidPredicate());

// Expression — SpEL, with the entity as the evaluation root. Under an explicit id,
// or named by its text (§2.2.1)
t.preCondition("has-payment-method", spel("paymentMethodId != null"))
    .preCondition(spel("paymentMethodId != null"));
```

The authoring forms above (reference, full `Condition<T>` instance, `BiPredicate<T, C>` — or its convenience `Predicate<T>` overload — and SpEL expression) are the Java-reachable arms of the Condition Descriptor (§3.6.1). YAML names the object by its class under `class:` instead, the factory resolving it before registration and the loader choosing the shape by the interface the class implements, so the two DSLs describe the same descriptor grammar with the class name serving as YAML's way of naming an object it cannot hold.

**One name per condition position.** Every form at a position shares its verb - `condition(...)` for a registration, a branch and a data trigger, `preCondition(...)` / `postCondition(...)` on a transition, `repeatWhile(...)` on an action - typed and untyped alike. The forms are told apart by type, which is what lets an implicitly-typed lambda select one: `Condition` takes three parameters, `BiPredicate` two, `Predicate` one, and an expression is an `Expression`. That type is what frees the one-argument form for both a reference and an expression: `condition("registered-id")` names a registration, `condition(spel("..."))` declares an expression, and the same holds for an event trigger's `filter(...)`. `Expression` names no language in a signature; `spel(...)` is the factory that does, so another language would be one more factory rather than another overload at every position.

### 4.8 Listeners and Hooks

#### 4.8.1 Listener Definition

A state listener is a pure functional contract over `(entity, context, change)`. The context is
typed `Object` — see §2.2.10 — and the `StateChange` says which state, which phase, and which
transition.

```java
@Component
public class SubscriptionActivatedListener
        implements StateListener<Subscription> {

    @Inject private AuditService auditService;

    @Override
    public void onState(Subscription subscription, Object context, StateChange change) {
        auditService.logStateChange(subscription,
                                    change.phase(),
                                    change.state().getId(),
                                    change.transition().getId());
    }
}
```

A transition listener is the same shape, but its context is typed — a transition declares exactly
one context type. The `TransitionExecution` carries the phase, the transition, the trigger that
fired it, and (at every hook but the start) the outcome.

```java
@Component
public class TransitionAuditListener
        implements TransitionListener<Subscription, ActivationContext> {

    @Inject private AuditService auditService;

    @Override
    public void onTransition(Subscription subscription, ActivationContext context,
                             TransitionExecution<Subscription> execution) {
        Trigger firedBy = execution.firedBy();
        auditService.log(subscription,
                         execution.phase(),
                         execution.transition().getId(),
                         firedBy == null ? "direct" : firedBy.getId(),
                         context.getActor());
    }
}
```

The same class registered at `onComplete`, `onError` and `onRejected` tells them apart through
`execution.phase()`; a listener registered at only one hook does not need to, since each phase has
its own hook.

An action listener is the same shape again, over the context the action itself declares. The
`ActionExecution` carries the phase, the qualified path of this invocation, the form the action was
authored in, the transition, the failure at the error hook, and — at both terminal hooks — how long
the body ran.

```java
@Component
public class ChargeAuditListener
        implements ActionListener<Subscription, BillingContext> {

    @Inject private AuditService auditService;

    @Override
    public void onAction(Subscription subscription, BillingContext context,
                         ActionExecution execution) {
        auditService.record(subscription,
                            execution.phase(),
                            execution.path(),          // e.g. activate/charge-card
                            execution.kind(),          // STEP, OPERATION or CHOICE
                            context.getPaymentMethodId(),
                            execution.error());        // null outside the error hook
    }
}
```

#### 4.8.2 Listener Registration

```java
// Transition listeners — attached inside the transition's configurer (see §4.3)
.transition("trial-to-active", "trial", "active", ActivationContext.class, t -> t
    .onStart("activation-start", new ActivationStartListener())
    .onComplete("activation-complete", new ActivationCompleteListener())
    .onError("activation-failure", new ActivationFailureListener())
    .onRejected("activation-refused", new ActivationRefusedListener()))

// State entry/exit listeners (attached to the state — see §4.2.2)

// Global transition listeners — registered on the definition. They fire for every transition,
// after that transition's own listeners, and take an Object context because they span
// transitions with differing context types.
stateMachineDef
    .onAnyTransitionStart("audit-any-start", new AnyTransitionAuditListener())
    .onAnyTransitionComplete("audit-any-complete", new AnyTransitionAuditListener())
    .onAnyTransitionError("audit-any-error", new AnyTransitionAuditListener())
    .onAnyTransitionRejected("audit-any-rejected", new AnyTransitionAuditListener());
// AnyTransitionAuditListener implements TransitionListener<Subscription, Object>; the
// TransitionAuditListener of §4.8.1 is typed to ActivationContext and would not compile here.

// Global state listeners — registered on the definition, alongside the states themselves.
// They fire for every state, after that state's own listeners.
stateMachineDef
    .onAnyStateEntry("audit-any-entry", new StateAuditListener())
    .onAnyStateExit("audit-any-exit", new StateAuditListener());

// Action listeners — attached to the action's own definition, wherever that definition is
// written: an SM-level registration, a member of a transition's body, or an inline member
// of a container. The listener then fires at every invocation of that action, from every call site.
stateMachineDef
    .step("charge-card", BillingContext.class, s -> s
        .using(new ChargeCardStep())
        .onError("charge-audit", new ChargeAuditListener()));

// Global action listeners — they fire for every action at every nesting depth, after that
// action's own listeners, and take an Object context because they span actions declared
// against differing context types.
stateMachineDef
    .onAnyActionStart("audit-any-action-start", new ActionAuditListener())
    .onAnyActionComplete("audit-any-action-complete", new ActionAuditListener())
    .onAnyActionError("audit-any-action-error", new ActionAuditListener());
```

Each hook accepts a listener instance or a
configurer (`Consumer<StateListenerDef<T>>` /
`Consumer<TransitionListenerDef<T, C>>` / `Consumer<ActionListenerDef<T, C>>`) for the cases that
also run async. A listener declared at a hook is unique only among that hook's
entries; registered listeners share one namespace across all three categories.

Note the asymmetry the action category forces on the shorthand registrations: an action declared
through `step(id, Step)` has no def behind it to hold an attachment, so a
listener needs the configurer form. That holds at every position — the state-machine registry, a
transition, a container member, and a choice's branch member — and is the same
shorthand-versus-configurer split the rest of the DSL already makes.

### 4.9 Execution and Usage

#### 4.9.1 Manual Transition Execution

```java
// Basic transition execution, for a transition declared without a context type
TransitionResult<Subscription> result = stateMachine
    .entity(subscription)
    .transitionTo("active");

// Transition with context — the host prepares the context object
SubscriptionContext context = new SubscriptionContext();
context.setSource("API");
context.setUserId(currentUser.getId());

TransitionResult<Subscription> result = stateMachine
    .entity(subscription)
    .transitionTo("active", context);

// Executing a transition by its id - the target follows from it, and it is
// how to pick one of several transitions sharing a source and a target
TransitionResult<Subscription> result = stateMachine
    .entity(subscription)
    .execute("trial-to-active", context);

// Asking first - a UI enabling its buttons, a batch skipping what may not move
StateMachine.EntityBinding<Subscription> binding = stateMachine.entity(subscription);
boolean mayActivate = binding.canTransitionTo("active", context);
boolean mayCancel = binding.canFire("cancel", context);
boolean mayActivateTrial = binding.canExecute("trial-to-active", context);
List<Transition> startable = binding.availableTransitions(context);
```

`canTransitionTo`, `canFire` and `canExecute` answer whether the matching `transitionTo`, `fire` or `execute` would start: `false` when nothing leaves the current state, the context does not fit, or a pre-condition rejects - the transition's, then for `canFire` the trigger's. `availableTransitions` lists, in declaration order, the transitions leaving the current state which `execute(transitionId)` would start with that context; a trigger's pre-conditions are not consulted, since a transition is directly invocable whatever triggers it carries. A query executes nothing and notifies no listener, a transition's rejected hook included. Its pre-conditions receive the read-only `Transition`, as a data trigger's gate does, and one that throws propagates to the caller. What `transitionTo`, `fire` and `execute` throw on, a query throws on too: an unknown state, trigger or transition id, an event or data trigger passed to `canFire`, and a target two transitions lead to from the current state.

#### 4.9.2 Event and Trigger Processing

```java
// Process an event — eventData is the payload exposed to event-trigger filters; the first
// trigger whose filter passes builds its transition's context through its mapping.
ProcessResult<Subscription> outcome = stateMachine
    .entity(subscription)
    .processEvent("CHECKOUT_FULFILLED", eventData);

if (outcome.fired()) {
    TransitionResult<Subscription> result = outcome.result().orElseThrow();
    log.info("Event fired trigger {} -> {}", outcome.firedTriggerId().orElseThrow(), result.success());
} else {
    log.info("No event trigger matched");
}

// Process a host-driven data change — re-evaluates the data triggers leaving the current
// state and fires the first whose gate holds, with the context its mapping builds. Also
// returns a ProcessResult.
ProcessResult<Subscription> dataOutcome = stateMachine
    .entity(subscription)
    .processDataChange();
```

#### 4.9.3 Replacing the Definition

```java
// One handle, held for the life of the process; what is behind it can change.
StateMachine<Subscription> stateMachine = subscriptionDefinition(rules).build();
stateMachine.getGeneration();                    // 1

// Later - an admin endpoint, a config change, a reloaded YAML document (§2.6).
StateMachineDef<Subscription> updated = subscriptionDefinition(newRules);
long generation = stateMachine.replaceDefinition(updated);   // 2

// A transition already running finishes on the topology it started under; everything that
// starts from here runs the new one. A rejected replacement changes nothing at all:
try {
    stateMachine.replaceDefinition(brokenDefinition);
} catch (TransfluxValidationException e) {
    // getGeneration() is still 2, and the state machine still runs `updated`
}
```

See §2.7 for what a replacement guarantees, what it refuses, and what it deliberately leaves alone.

### 4.10 Configuration and Integration

#### 4.10.1 Configuration

There is no process-wide configuration. What a definition needs is declared on the definition: where async work runs - `withAsyncExecutor(...)` or `withAsyncPool(threads, queueCapacity[, threadFactory])` on `StateMachineDef`, released by `StateMachine.close()`, which shuts down a pool the framework built and leaves a host-supplied executor alone; the class loader its expressions resolve type references through, `withClassLoader(...)`; the bean resolver `@name` resolves through, `withBeanResolver(...)` (§3.9); and what each execution's id is drawn from, `withExecutionIdFactory(...)` (§2.2.4), which a replacement declaring none does not inherit. A pool's lifetime is the machine's, and a definition may be owned by a hot-reloaded plugin loader, so neither belongs to the process.

#### 4.10.2 Spring Integration

The optional `transflux-spring` starter auto-configures two beans:

- a `ComponentFactory` (§6.2) backed by the application context, so a class a YAML document names is a bean, or a class Spring creates and injects;
- a `YamlDefinitionLoader` preconfigured with that factory, a bean resolver over the context for `@name` (§3.9) and `bean:` (§3.1.5), and a classpath definition source. A `bean:` key resolves when the document is loaded — inside the machine's `@Bean` method — so a component bean a document names must not depend on the machine it serves.

The Java DSL needs nothing from it. A machine is a `@Bean` method which passes the host's beans to the DSL, and a component library is a bean whose `register` method is attached with `include(...)` (§4.1.3). `StateMachine` is `AutoCloseable`, so Spring closes a machine bean, and with it a pool the framework built, at shutdown.

```java
@Configuration
public class SubscriptionMachines {

    @Bean
    public StateMachine<Subscription> subscriptionStateMachine(BillingComponents billing,
                                                               ActivateSubscription activate) {
        return Transflux.defineStateMachine(Subscription.class)
            .include(billing::register)
            .withStateResolver(s -> s.getStatus().name())
            .withStateApplier((s, id) -> s.setStatus(SubscriptionStatus.valueOf(id)))
            .state("trial")
            .state("active")
            .transition("activate", "trial", "active", SubscriptionContext.class, t -> t
                .step("activate", activate))
            .build();
    }

    @Bean
    public StateMachine<Order> orderStateMachine(YamlDefinitionLoader loader) {
        return loader.load("order.transflux.yml", Order.class).build();
    }
}

// Usage in service
@Service
public class SubscriptionService {

    @Inject private StateMachine<Subscription> subscriptionStateMachine;

    public void activate(Subscription subscription, SubscriptionContext context) {
        TransitionResult<Subscription> result = subscriptionStateMachine
            .entity(subscription)
            .transitionTo("active", context);

        if (!result.success()) {
            throw new ActivationException(result.error());
        }
    }
}
```

There is no `@EnableTransflux`, since Transflux has no infrastructure beans to switch on, no properties-bound configuration, since no process-wide setting exists (§4.10.1), and no bean discovery: the components a machine uses are named in its definition.

#### 4.10.3 Metrics

There is no metrics SPI. Counters and timings come from the listeners: a transition listener receives each execution's `TransitionResult`, with its outcome and duration, at the complete, error and rejected hooks, and an action listener each action's duration (§2.2.10). A first-party Micrometer module built on them is post-1.0 (§7.2).

```java
TransitionListener<Object, Object> metrics = (entity, context, execution) ->
    meterRegistry.timer("transflux.transition",
            "transition", execution.transition().getId(),
            "outcome", execution.phase().name().toLowerCase())   // complete, error or rejected
        .record(execution.result().duration());

Transflux.defineStateMachine(Subscription.class)
    .transitionListener("metrics", metrics)
    .onAnyTransitionComplete("metrics")
    .onAnyTransitionError("metrics")
    .onAnyTransitionRejected("metrics")
    // ...
```

---

## 5. Non-Functional Requirements

### 5.1 Performance
- Minimal overhead for simple transitions.
- Optimized trigger evaluation and matching.

### 5.2 Observability
- Metrics through the listener SPI: each transition's outcome and duration, each action's duration (§4.10.3).
- Configurable logging with predictable logger names.
- First-party Micrometer / OpenTelemetry integrations are post-1.0 (see §7.2).

### 5.3 Maintainability
- Clear separation of concerns.
- Reusable component design.
- Comprehensive documentation and examples.
- Consistent API patterns across the two DSLs.

## 6. Integration Requirements

### 6.1 Dependency Injection

For 1.0, Transflux supports:
- **Spring** — the optional `transflux-spring` starter: a context-backed `ComponentFactory` and a preconfigured YAML loader (§4.10.2).
- **Manual wiring** — the host passes its components to the DSL, and attaches a library with `include(...)` (§4.1.3) — for environments without a DI framework, or for embedding Transflux in non-Spring applications.

Additional DI frameworks (Guice, CDI / Weld, Dagger 2) are deferred to a Post-1.0 theme (see §7.2). The framework-agnostic abstraction proposed in earlier drafts is part of that same Post-1.0 theme; in 1.0 there is no multi-framework layer: a container plugs in through `ComponentFactory` (§6.2), which only YAML `class:` references go through, since the Java DSL takes instances, and through the bean resolver a YAML `bean:` key goes through (§3.1.5).

### 6.2 Component Factory

`ComponentFactory` (`org.transflux.core`) is the one path through which a class a definition names becomes an instance (§3.1.5). It receives a class and returns an instance usable at the position the class was named at; nothing is registered with it. `ComponentFactory.reflective()`, the default, invokes the class's accessible no-argument constructor. A host hands its own to the YAML loader to give out instances its container manages, which is all the Spring starter's factory is (§4.10.2). A class with collaborators is created by such a factory: there are no named registrations, no constructor parameters in YAML, and no dependency graph of the framework's own. Since the factory is handed a class, a document that has to pick one of two beans of a class names it with `bean:`, which the bean resolver answers and the factory never sees (§3.1.5).

The richer multi-framework abstraction (Guice / CDI / Dagger integration, framework-agnostic adapter pattern) is part of the Post-1.0 DI Expansion theme.

---

## 7. Roadmap

### 7.1 v1.0 Scope

The 1.0 release is the **smallest useful core** of Transflux: a programmatic and YAML DSL for defining state machines with conditions, actions, triggers (manual, event, host-driven data), listeners, and compensations — running in a single JVM, against host-owned in-memory entities.

In-scope capabilities:

- **Core abstractions** — `StateMachine`, `State`, `Transition`, `Step` (an action's Java body; operations and choices are declared), `Context`, `Condition` (Pre/Post), `Trigger` (Manual, Event, host-driven Data), `Listener` (state entry/exit, transition start/complete/error/rejected, action start/complete/error), `Compensation`.
- **State resolver + applier** — host-supplied instances; a lambda is the idiomatic form.
- **Both DSLs at parity** — programmatic builder and YAML DSL cover the same surface area, including listener types and condition descriptor forms.
- **Component libraries** — reusable component definitions with imports (YAML) and `include(...)` (Java).
- **Condition descriptor grammar** — instance, predicate, expression, reference, plus YAML's `class:` and `bean:`.
- **Choices** — sequential branch evaluation with default fallback.
- **Compensation engine** — LIFO stack, unified `Compensation<T, C>` interface, exception-specific compensation strategies.
- **Optional Spring starter** — a context-backed `ComponentFactory` and a preconfigured YAML loader (§4.10.2).
- **Metrics through listeners** — no metrics SPI; a host's listener records counters and timings (§4.10.3).
- **Testing** — Spock specifications against the library itself. A dedicated `TestStateMachine` harness with AssertJ-style assertions is post-1.0 and ships as a separate artifact.

### 7.2 Post-1.0 Themes

The themes below are deferred to one or more post-1.0 releases. They are grouped by intent rather than by sequence — actual ordering and version assignment lives in `todo.md`.

- **Persistence** — pluggable state-machine definition storage, transition history auditing, entity state persistence and recovery.
- **Distributed Execution** — clustering, distributed locks, cluster-aware triggers, cross-node coordination, failure handling in distributed environments.
- **Trigger Expansion** — `TimerTrigger` / cron-based triggers (with Quartz Scheduler), `SignalTrigger` for framework-wide signals, automatic data-change detection (background watching, ORM integration).
- **Long-Running / Durable Executions** — checkpoint and resume, async-first operations, progress tracking, distributed transaction support, BPMN compatibility considerations.
- **DI Framework Expansion** — Guice, CDI (Weld), Dagger 2 integrations; framework-agnostic DI abstraction; matrix-tested compatibility.
- **Observability** — first-party Micrometer metrics, OpenTelemetry tracing, structured logging with MDC, health-check framework, dashboard templates.
- **Testing Framework** — `TestStateMachine` harness, transition-path recording, AssertJ-style assertion DSL — shipped as a separate artifact (`transflux-test` or similar).
- **IDE Tooling** — JetBrains and VSCode plugins (syntax highlighting, cross-language navigation, validation, visualization). Tracked separately in `ide-plugin-roadmap.md` and likely a separate repository.
- **Advanced DSL Features** — YAML anchors / template inheritance, parameterized components.
- **Watcher-driven definition reload** — `ReloadableDefinitionSource` extension to `DefinitionSource` (§2.6) exposing a change-notification hook; a built-in driver that polls or subscribes to the source and calls `replaceDefinition` (§2.7) when the source signals a change. The manual swap primitive ships in 1.0; this Post-1.0 work is the convenience layer that makes reload automatic. Includes file-watcher and database-change-feed drivers as ships-with options.
- **Resilience Patterns** — Resilience4j integration, configurable retry strategies, circuit breakers, exponential backoff.
- **Plugin System** — extension points, plugin discovery and loading, plugin lifecycle management; built-in plugins for database persistence, message-queue integration, REST API for external triggers, and monitoring/alerting.
