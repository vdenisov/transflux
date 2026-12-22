> Part of the [Transflux roadmap](../../todo.md). Shipped as v0.5.x; kept verbatim as the record of what landed. Combined design and work list: sections 2-4 are the design, section 6 is the work.

## Phase 5b: Pre-Release Simplification (v0.5.x, before Phase 6)

## 1. Summary

**Problem.** A whole-project review after Phase 5 found four functional gaps the contracting sample would hit, several subsystems much larger than their use cases, and Phase 6 items that duplicate what already exists. After Phase 6 the surface gets a sample application, user documentation and a Spring module written against it, so every method removed now is a method not documented, not showcased and not supported.

**Decision.** One phase between 5 and 6 which closes gaps and removes surface. Its largest part is the action model (section 2): a step is a leaf, a declaration is either in place or registered, every action receives the entity and one typed object, async work is a transition's tail, and a loop is a property of an action. Sections 3 and 4 hold the smaller decisions. Every topic of the review is settled, and an item ends with the alternatives it rejected.

**Rollout.** No switch: the public API is unstable before 1.0 and nothing is published. Each work item is one commit (or a short series) directly on `main`, with `requirements.md`, CLAUDE.md, the README, the JSON Schema and the corpus corrected in the same commit. Phase 6 and the contracting sample start once the work items of section 6 are done; their documents are edited per section 5.

The phase is called 5b rather than 5.5, since "§5.5" already means the handle/snapshot work inside Phase 5; 4b is the precedent.

## 2. The action model

The premise: about 90% of the steps of a real flow are one-off and belong where they run, as a BPMN activity does. The reusable rest is validations (permission and consistency checks), notifications, and whole operations - a generic "create" or "withdraw" wrapped by several transitions. The model serves the first group in place and the second through registrations.

### 2.1 The model in one page

| Term | Meaning |
| --- | --- |
| Action | Anything which sits in a flow: a step, an operation or a choice. Every action has an id, and its def may carry a compensation, listeners and a loop condition |
| Step | A leaf: a Java body, the `Step<T, C>` a host implements. It does work and dispatches nothing (2.2) |
| Operation | An ordered list of members |
| Choice | Branches; the first whose condition holds runs |
| In place | Declared and run at one position, on the enclosing context, referenced by nothing; named by its path (2.3) |
| Registered | Declared at state-machine level with a type of its own, reached through `run` (2.3) |
| Context | The one typed object an action receives beside the entity: the flow's state in place, the registered action's own type otherwise (2.4) |
| Mapping | What a call site writes when the caller's context does not fit the callee's type: `to` builds the callee's object, `from` writes results back (2.4) |
| Body, tail | A transition's two sequences: the body is its synchronous work, the tail is detached and nothing waits for it (2.5) |

```java
Transflux.defineStateMachine(Offer.class)
    // registered: reusable, reached by run
    .step("check-permission", PermissionCheck.class, checkPermission)
    .step("notify", NotifyInput.class, notify)
    .operation("fund-escrow", EscrowContext.class, op -> op
        .step("reserve", new ReserveEscrow())                                  // a one-off inside a reusable operation
        .step("capture", s -> s
            .using(new CaptureFunds())
            .withCompensation(new ReleaseFunds())))

    // a flow: one-offs in place, reusable actions by reference
    .transition("fund", "accepted", "funded", FundingContext.class, t -> t
        .run("check-permission", (offer, c) -> new PermissionCheck(offer.clientOrg(), c.actor(), FUND_OFFER))
        .step("validate-offer", new ValidateOffer())
        .run("fund-escrow",
             (offer, c) -> new EscrowContext(offer.escrowId(), c.amount()),    // to
             (c, escrow) -> c.setReservationId(escrow.reservationId()))        // from
        .asyncActions(tail -> tail
            .run("notify", (offer, c) -> new NotifyInput("offer-funded", c))
            .step("mirror-ledger-entry", new MirrorLedgerEntry())))
```

```yaml
transitions:
  - id: fund
    from: accepted
    to: funded
    actions:
      - run: check-permission
        input:
          organization: "#entity.clientOrg"
          person: "#context.actor"
          permission: FUND_OFFER
      - step: validate-offer
        class: com.example.ValidateOffer
      - run: fund-escrow
        input: { escrowId: "#entity.escrowId", amount: "#context.amount" }
        output: { reservationId: "#result.reservationId" }
    asyncActions:
      - run: notify
        input: { template: offer-funded, data: "#context" }
      - step: mirror-ledger-entry
        class: com.example.MirrorLedgerEntry
```

A value is a SpEL expression when it starts with `#` or `@`, and a literal otherwise, converted to the type it is written into; `input:` evaluates against the entity, with `#entity` and `#context`, and `output:` against the callee's context, with `#result` and `#context`.

The member grammar is the same in all five positions which hold a sequence - a transition's body, its tail, an operation, a branch and a default branch:

| Verb | Forms | What it does |
| --- | --- | --- |
| `run` | `(id)`, `(id, to)`, `(id, to, from)` | References a registered action |
| `step` | `(id, step)`, `(id, cfg)` | Declares a step in place |
| `operation` | `(id, cfg)` | Declares an operation in place |
| `choice` | `(id, cfg)` | Declares a choice in place |

That is 7 methods on `ActionSequence`, down from 41.

**Why the model changed.** The issues found in the action grammar had one cause: three concepts each did two jobs.

| Concept | The second job | Now |
| --- | --- | --- |
| A step's body | Also an orchestrator, through `run` / `fork` on the transition it was handed | A leaf (2.2) |
| A declaration in place | Also a registration: it entered its container's scope, siblings and Java bodies could reference it, and it could carry a context and a mapper of its own | Referenced by nothing (2.3) |
| A context | Also the argument list of a reusable action | One object, built at the call when the caller's does not fit (2.4) |

### 2.2 A step is a leaf (M1, M7)

- A Java body does work and cannot dispatch framework actions. Orchestration is declarative only: a sequence, a choice, a loop (2.6).
- `execute(entity, context, transition)` receives the read-only `Transition`.
- A step which needs parallelism does it in Java and returns when it is done; to the framework it is a synchronous leaf.
- The interface a host implements is `Step<T, C>`, not `Action<T, C>`. "Action" stays the umbrella word (`ActionDef`, `ActionSequence`, `ActionListener`, `ActionKind`, YAML `actions:`), and nothing there is renamed. `step` and `operation` stay two nouns.

With the rename every host-implemented interface is named after the verb which takes it: `Condition` / `condition`, `Compensation` / `withCompensation`, `Step` / `step`. In the public API the interface appears at `step(...)` and `using(...)` positions only. It is not the split the action-model unification removed: that had two host interfaces because an operation could be written in Java, and there is one now. Inside `core.impl` the executors synthesized for an operation and a choice get a package-private interface of their own, so an operation's executor is not a `Step`.

What goes:

- `ExecutingTransition`, with the 3 `run` and 6 `fork` forms a Java body dispatched through, and the runtime-only context check at a body's pass-through.
- The no-argument `withAsyncPool()`, which existed for forks the build could not see.

What it costs: work which loops over actions or fans out, and can't be written with 2.6, is one step which calls Java services directly and has one compensation.

| Alternative | Verdict | Reason |
| --- | --- | --- |
| Keep dispatch from a body as the imperative escape | Rejected | The build can't see what a body dispatches, which is what the scope stack, the runtime context checks and the no-argument pool existed for. Its cases are covered: repetition by 2.6, complex conditions by a Java `Condition` feeding a choice, parallelism inside the step |
| One noun, `operation`, for a Java body and for a member list alike | Rejected | It saves one verb, one def type and one YAML pool. The single def then offers `using` and every member verb together, so "a body and members at once" compiles and is refused at build, and the verb no longer says leaf or group. What does not depend on the body sits on the shared base instead: compensation, listeners and the loop |
| Keep `Action` for the interface and rename the umbrella | Rejected | The umbrella is the far wider use: listeners, paths, payloads, YAML |
| `Task` or `Delegate` for the interface | Rejected | A third word beside `step(...)` and `StepDef` |

### 2.3 In place or registered (M2, C1)

- **In place:** declared and run at one position. It takes the enclosing context, keeps its compensation, listeners and loop, and nothing can reference it. Its id is a path segment, and the path is its name, so the id is unique among everything sharing its parent: its own sequence, all branches of one choice together (a branch adds no segment), and a transition's body together with its async actions (both start at the root). It may not equal an id a `run` under the same parent names. It claims nothing in the shared namespace, so it may equal a registered id.
- **A condition declared in place** follows the same rule: nothing references it, so its id is unique only within its own list (a transition's pre-conditions, its post-conditions, one trigger's conditions) and may equal a registered id. A listener declared in place follows it too (item 29): nothing references it, so its id is unique only within its hook's list, and a listener serving several hooks is registered or declared at each. A trigger declared in place keeps a state-machine-wide id: the host fires it by that id.
- **Registered:** at state-machine level only (or in a library, 4.2). It declares the type it runs against, its id is unique state-machine-wide, and it is reached through `run`.
- A step used twice inside one operation and nowhere else is registered, or the same instance is given to two in-place steps, which is how BPMN reuses a delegate.
- A step is taken as `Step<? super T, ? super C>` wherever it is passed - the in-place instance form, `using(...)` and the typed instance registrations - and a compensation as `Compensation<? super T, ? super C>` at `withCompensation(...)` and `forException(...)`, so a step written against a wider context is used as it is, with a compensation written against the same. In YAML a step's `class:` and a `compensation:` may declare the enclosing context or a supertype of it.

What `? super C` means: the *step* is written against the wider type and is handed the narrower one, an object which has everything the step expects and more. The reverse stays rejected. It is the rule the entity already follows with `? super T`.

```java
interface HasBar { String getBar(); }
class FundingContext implements HasBar { String getBar(); String getBaz(); }

class LogBar implements Step<Object, HasBar> { ... }               // uses getBar() only
TransitionDef<Offer, FundingContext> t;
t.step("log-bar", new LogBar());       // compiles: the step receives a FundingContext, which is a HasBar

class NeedsBaz implements Step<Object, FundingContext> { ... }     // uses getBar() and getBaz()
BranchDef<Offer, HasBar> b;
b.step("needs-baz", new NeedsBaz());   // rejected: the branch has only a HasBar to give it
```

An action which needs a context of its own is registered, where today it could be declared in place:

```java
// today: declared where it is used, with a context and a mapper of its own
.transition("fund", "accepted", "funded", FundingContext.class, t -> t
    .operation("fund-escrow", EscrowContext.class, "escrow-from-funding", op -> op
        .step("reserve", new ReserveEscrow())
        .step("capture", new CaptureFunds())))

// after: registered once, reached through run
.operation("fund-escrow", EscrowContext.class, op -> op
    .step("reserve", new ReserveEscrow())
    .step("capture", new CaptureFunds()))
.transition("fund", "accepted", "funded", FundingContext.class, t -> t
    .run("fund-escrow", (offer, c) -> new EscrowContext(offer.escrowId(), c.amount())))
```

What goes:

- The 24 shapes of `ActionSequence` which gave an in-place declaration a context of its own (pass-through, an inline mapper, a mapper's id; for a step, an operation and a choice; forked or not). In YAML, `context:` and `mapper:` on a `step:` / `operation:` / `choice:` entry.
- The per-container scopes, the scope stack of an execution, the choice's own scope, and the visibility rules of `requirements.md` §4.5.2.5.
- `flatten()`, which copied every ancestor's components into every scope: 12 MB at 700 registered steps, 120 operations and 30 transitions, 1.6 GB at 10,000 steps and 1,500 operations.

What it costs:

- A group with its own context which belongs to exactly one call site is declared away from it, and its id becomes visible to the whole state machine.
- Branches of a choice can't share a step declared in a sibling branch.
- The sample loses two rows: lexical visibility, and an inline declaration with its own context.

| Alternative | Verdict | Reason |
| --- | --- | --- |
| Keep an in-place id referenceable inside its container (today) | Rejected | It is the hybrid of the two forms. It serves a step used twice inside one operation, and costs the scopes, their flattening and the visibility rules |
| Registrations on the action itself (a private pool) | Rejected | Every one-off is written twice and linked by a string |
| Registrations only; a sequence holds `run` and nothing else | Rejected | The cleanest grammar, but about 630 of the 700 activities of a real model land in one flat pool, and a flow shows only ids |
| Keep the in-place pass-through shape (`step(id, Class<N>, step)`) | Rejected | Its one use which is not a mapping is a step written against a wider context, and `? super C` covers that without a method |

### 2.4 Context and mapping (M3, M6)

- Every action receives the entity and one typed object. `execute` has no third argument.
- In place, the object is the flow's context.
- A registered action declares its own type. Where the caller's context fits it, `run(id)` hands the context over as it is.
- Where it does not fit, the call site writes a mapping: `to` builds the callee's object from the entity and the context, and an optional `from` writes results back into the caller's context once the callee returned.
- A mapping is lambdas at the call, or an instance of a `ContextMapper` class. Mappers are not registered and not referenced by id.
- In YAML a `run:` entry carries an `input:` block of named values bound to the components of the callee's type, and an `output:` block for the write-back - or, in place of both, a `mapper:` key naming a `ContextMapper` class, instantiated as any `class:` is.
- The host uses the same shape: `fire("withdraw", ctx)` passes one object, and "withdraw, parametrized for a replacement" is that object.

Parameters, the context, or both are fields of the one object:

| The action needs | Its type | Call site |
| --- | --- | --- |
| The entity only | none | `run("x")` |
| The flow's context | an interface the context implements | `run("x")` |
| Parameters only | `PermissionCheck(organization, person, permission)` | `run("check-permission", (offer, c) -> new PermissionCheck(...))` |
| The context and parameters | `NotifyInput(template, NotificationData data)` | `run("notify", (offer, c) -> new NotifyInput("offer-funded", c))` |
| A context of its own, with results | `EscrowContext` | `run("fund-escrow", to, from)` |

**Results.** The write-back is the general way: a reusable sub-operation has a context of its own which its steps fill, and its caller decides what to copy back. Where a write-back is too much - a single step returning one value - the callee's object can carry a sink or a holder the caller's context owns:

```java
.run("find-permitted-orgs", (offer, c) ->
    new PermissionQuery(c.actor(), c.candidateOrgs(), FUND_OFFER, c::setPermittedOrgs))   // the sink is a field
.choice("route-by-permitted-orgs", ch -> ...)                                              // reads c.permittedOrgs()
```

YAML can't write a method reference, so there the value names a mutable holder the context owns (`result: "#context.permittedOrgs"`). A plain yes/no check needs none of this: it is a pre-condition written as a predicate or an expression which calls the service with its arguments - `@permissions.check(#entity.clientOrg, #context.actor, 'FUND_OFFER')`, through G7's resolver.

What goes: `mapper(id, ...)` and `mapperDef(...)` registrations, `run(id, mapperId)`, the YAML `mappers:` pool, and a registered id or an expression block under `mapper:`.

What it costs: an action which needs both the flow's context and parameters gets the context as a field (`input.data().offerId()`), and the call site wraps it.

| Alternative | Verdict | Reason |
| --- | --- | --- |
| A third argument, `Step<T, C, I>` | Rejected | A type parameter on the interface and every def, paid by the actions which have no inputs; an operation has to forward its inputs to its members |
| Parameters on the instance in YAML (`params:` beside `class:`) | Rejected | In a Spring host a step is a singleton bean; in the Java DSL a constructor argument works without any support |
| No write-back; results only through a sink in the callee's object | Rejected | Every reusable operation's context would carry references to its callers |
| A write-back for operations only | Rejected | `run` does not say what form the callee has |
| Mappers registered and referenced by id | Rejected | An argument list is written at the call; a mapper class is still shared by instantiating it at each call |
| A mapping which sees the context only (today's `mapTo`) | Rejected | A permission check reads the organization off the offer |
| A SpEL constructor call as the YAML spelling (today's `mapTo:`) | Rejected | Named values checked against the type's components read as a Camunda input mapping does, and a mistyped name fails at load |
| A new name for `ContextMapper` which says "input" | Rejected | With both directions it is the right name |

### 2.5 Async work: a transition's tail (C8, C5)

The property wanted is a clean split: nothing before it is async, everything after it is, and no two actions of one transition run in parallel.

```java
.transition("fund", "accepted", "funded", FundingContext.class, t -> t
    .run("reserve-escrow")
    .step("capture-funds", new CaptureFunds())
    .asyncActions(tail -> tail
        .run("notify", (offer, c) -> new NotifyInput("offer-funded", c))
        .step("mirror-ledger-entry", new MirrorLedgerEntry())))
```

| Rule | Decision | Reason |
| --- | --- | --- |
| Where | On a transition only: `asyncActions` in both DSLs. An operation is always synchronous, and an action's def carries nothing async | A tail which started when its operation completed would run beside the rest of the flow, behind the `run` which reaches it, and for a transition which may still fail |
| When | As the last thing before control returns to the host: after the post-conditions, the state applier and the listeners (sync ones run, async ones submitted) | A tail runs only for a transition which succeeded, and never beside its sync listeners. It is the rule of G4: nothing is told that the transition happened until it has |
| Grammar | The full member grammar of 2.1 | A fifth sequence position costs no verbs, and a one-off job stays in place |
| Order | One worker, declaration order | Tail members never run beside each other either |
| Failure | Each top-level member is its own unit: its failure is logged, its own compensations are drained, and the next member still runs | A failed e-mail must not cost the audit write; all-or-nothing is one `operation` as a single member |
| Context | A mapping's `to` runs on the submitting thread, at submission, and a top-level member has no write-back. An in-place member shares the flow's context with the host, so `ForkableContext` and the shared-context warning stay | Nothing waits for the tail |
| Rejection | No policy: when the executor can't take async work, it runs on the submitting thread. This holds for the tail and for async listeners alike | Nothing is lost silently, and saturation shows as back-pressure on the host's call. It needs a catch around the submission and nothing else |
| Listeners | A listener is async through its def, by plain `withAsync()` | - |

What goes:

- `fork` (6 forms), `forkStep`, `forkOperation`, `forkChoice`, the YAML `fork:` key, the per-member `forked` flag and the `definitionForks()` walk.
- The rejection policy altogether: the `AsyncRejectionPolicy` type, `withAsyncRejectionPolicy` on the state machine and on an action's def, `withAsync(policy)` on a listener, `fork(id, ..., policy)`, and the YAML `onRejection:` key wherever it sits.
- What served `BLOCK`: `AsyncRejectionHandler`, the fair queue, and the host-executor build and swap checks.

The tail is in effect an expressive form of an async listener on the transition's completion: it is written as a part of the flow, in the member grammar. What is lost against today: async work in the middle of a flow, and async work which outlives a transition that later fails. Both are reachable through an async action listener, which is an observer and can't be mistaken for a part of the flow.

| Alternative | Verdict | Reason |
| --- | --- | --- |
| `fork` verbs per member (today) | Rejected | They double every member form. `a, fork(b), c` runs `b` beside `c` on one context, and a fork inside an operation runs beside whatever follows the `run` which reached it |
| A decorator, `step("notify", async(notify))` | Rejected | It covers one of four forms: there is nothing to decorate in `run("id")`, and the configurer and listener forms are lambdas javac can't tell apart under one name |
| `withAsync` on an action's def, as on a listener's | Rejected, after being settled once | `run("b")` reads as synchronous while `b` runs beside the next member, possibly on the same context |
| The same, with a build rule "an async action only as the last member" | Rejected | An operation may still hide a tail behind a `run` |
| A split marker inside any sequence | Rejected | The same |
| A tail which holds references only | Rejected | A reduced grammar of its own, and a one-off job would have to be registered |
| The tail started when the body's last member returned | Rejected | A post-condition or the applier can still fail the transition, and the tail would already be notifying for it; it would also run beside the sync listeners |
| The tail as one all-or-nothing sequence | Rejected | Its members are independent jobs |
| A transition's body as one operation instead of a member list | Rejected | A wrapper with an invented id on every transition, one more level on every reported path and in YAML; it is the single slot Phase 4b §4b.5.3 removed |
| Early start, for latency | Not offered | An async listener on the action it follows covers the notification case |
| A tail on an operation | Post-1.0 (P2) | Only as a deferred tail: the operation contributes tail work, and all of it starts at the end of the transition, once it can't fail any more. It lets a reusable operation, or a branch of a choice, carry async work of its own, and it is not a form of parallelism. Additive: one method on `OperationDef` and one YAML key |
| A configurable rejection policy, on the machine, a tail or a listener | Post-1.0 (P2) | `DROP` loses work most tails can't afford to lose, and a per-item policy has no meaning while the tail is one submission. Revisited with the concurrency rework: policies, configurable pools, virtual threads |
| Always block instead of running on the caller | Rejected | It needs the blocking handler, the fair queue, the host-executor checks and the self-deadlock escape |
| Fork and join | Post-1.0 (P2) | Async/await with parallel sub-operations, timeouts, error handling and rollbacks. A block whose end is the join has no tokens to count, and nothing here is in its way |

### 2.6 Loops (M5)

- A loop is a property of an action: `repeatWhile(condition)` on the def of a step, an operation or a choice, `while:` in YAML. Java can't spell `while`.
- The condition takes the standard condition forms and is checked before each iteration, so zero iterations is legal. It reads what the action receives: the flow's context in place, its own type for a registered action.
- `maxIterations` is optional and is a guard: reaching it fails the transition with `TransfluxIterationLimitException`, named after the setter, a `TransfluxExecutionException` carrying the action's path and the limit, so a compensation route tells it apart by type.
- Each iteration is a full invocation: its compensation is captured and its listeners fire every time, and after a failure every iteration's entries drain in LIFO order. A reported path carries no iteration index: each iteration records the same path again, as a registered action run twice from one container already does, and `ActionPath` stays a list of ids.
- The context is produced once for the whole loop, before the condition is first checked, never per iteration: pass-through hands the context over as it is, and a mapping's `to` runs once, so the condition and every iteration see one object - which is what lets a counter or a cursor in it advance - and its `from` writes back once, after the loop ends normally.
- The instance form `step(id, step)` has no def to carry a loop.

```java
.operation("release-milestones", op -> op
    .repeatWhile("has-unreleased-milestone")
    .step("release-next", new ReleaseNextMilestone()))
```

```yaml
- operation: release-milestones
  while: has-unreleased-milestone
  actions:
    - step: release-next
      class: com.example.ReleaseNextMilestone
```

"Run N times" is a condition over a counter in the context, and a `forEach` is a cursor there.

**Retry.** The loop does not catch a failure: a step which throws fails the transition at once. A retry is a step which handles its own exceptions - a retryable one is logged and swallowed, any other propagates - and repeats while it has not succeeded, the guard doing the failing. Its compensation has to tolerate an attempt which did nothing.

```java
.step("charge-card", s -> s
    .using(new ChargeCard())               // leaves c.chargePending() true after a retryable failure
    .repeatWhile("charge-pending")
    .maxIterations(3))                     // still pending after 3 attempts: the transition fails
```

| Alternative | Verdict | Reason |
| --- | --- | --- |
| A member form of its own, `loop(id, cfg)` | Rejected | One more verb, def type and registration kind for the same thing |
| `while` on an operation only | Rejected | A single step which repeats would need a wrapper |
| `forEach` over a collection | Rejected | It needs an item variable, and the typed model has no slot for one |
| The limit as a count which ends the loop | Rejected | A runaway loop would end silently with its work unfinished |
| Retry on a thrown exception, with backoff | Post-1.0 | The resilience theme in `todo.md` |
| A guard, `when:` on an operation or on any member | Post-1.0 (P2) | "Run this only if" without a single-branch choice. On any member it needs a second form of every Java verb; on an operation it is one setter and one key. Additive either way |

### 2.7 Compensation routes (C4)

- Routes stay, one call per route: `forException(type, compensation)`, beside the fallback `withCompensation(compensation)`.
- There is no guard: `matching(...)` and the YAML `guard:` block go.
- A compensation receives the failure: `compensate(entity, context, failure)`, the failure being the one which ended the transition - what a route is matched against.
- Routes are tried in declaration order and the first match wins. A route which misses says nothing; the fallback or the dynamic hook answers.
- A route shadowed by an earlier, broader one is a build error.

```java
.step("charge-card", s -> s
    .using(new ChargeCard())
    .withCompensation(new Refund())
    .forException(GatewayTimeoutException.class, new ReconcileLater())
    .forException(CardDeclinedException.class, new BlacklistCard()))   // checks isPermanent() itself
```

```yaml
compensation: com.example.Refund
compensationRoutes:
  - exception: com.example.GatewayTimeoutException
    compensation: com.example.ReconcileLater
  - exception: com.example.CardDeclinedException
    compensation: com.example.BlacklistCard
```

What goes: the route which is opened and closed (the 4-parameter `CompensationRouteDef`, the "opened but never closed" build check, the wildcard return types on three defs), the guard which may itself throw, the shadowing warning, and the YAML `guard:` block with its binding row in `requirements.md` §3.9.

What it costs: a guard which rejected fell through to the next route or to the fallback, and an `if` inside a compensation does not. `BlacklistCard` above does the refund itself for a decline which is not permanent, or the two are one class.

| Alternative | Verdict | Reason |
| --- | --- | --- |
| Keep `matching` in Java and drop only the YAML `guard:` | Rejected | It keeps the opened-and-closed route def and everything around it, to save the fall-through |
| No guard, and `Compensation` left without the failure | Rejected | A compensation which can't see the failure can't branch on it |
| A shadowed route as a warning | Rejected | Without guards it is always provable, and it is never intended |

## 3. Transitions and firing

| # | Decision | Notes |
| --- | --- | --- |
| G1 | A query for "may this fire": `canFire(triggerId[, ctx])`, `canTransitionTo(target[, ctx])` and `availableTransitions([ctx])` on `EntityBinding`. | `false` when nothing leaves the current state, the context does not fit, or a pre-condition (the transition's or the trigger's) rejects; an unknown id still throws. Nothing is notified and nothing is executed. Conditions receive the read-only `Transition` the data-trigger gate is probed with. `canFire` refuses an event or data trigger id, as `fire` does. |
| G2 | A transition may leave several states. | 3.1. |
| G3 | No failure target; the pattern is documented instead. | A failed transition leaves the entity in the source state; the host reads `TransitionResult.error()` and fires the follow-up transition itself. A compensation may change the entity's data on the way out, but it can't express another transition: the reentrancy guard is still held, and a transition has one target. Goes into `requirements.md` §2.5 and the sample's `PATTERNS.md`. |
| G4 | State `onExit` fires only for a transition which succeeded. | Today it fires before the body, so also for a transition which then fails and never leaves the state. New order: start ... body ... post-conditions ... applier ... `onComplete`, source `onExit`, target `onEntry`. The caveat "an exit notification does not imply the transition succeeded" goes away. |
| G5 | A transition which declared a context rejects `null`. | Targeted entry points (`transitionTo`, `fire`) throw; `processEvent` / `processDataChange` treat it as ineligible and keep scanning. `Object` keeps accepting anything including `null`, `Void` keeps rejecting non-null. |
| G6 | The event payload stays filter-only. | Preparing the context from all available data is the host's job: one event may trigger several actions with different contexts. |
| M4 | The entity stays the machine's. | A flow over two entities is two transitions fired by the host: replacing an offer is a withdraw of the old one and a create of the new one, each parametrized through its firing context. |
| C9 | The trigger catalog is removed, and no state or transition catalog is added. | `getTriggers()`, `getTriggers(Class)` and `getTrigger(id)` on `StateMachine` go, and `Trigger.getTransitionIds()` with them. The `Trigger` types stay: a transition listener's payload reports which trigger fired. A host can't act on a trigger it only discovered - firing needs a meaning and a context which its own code supplies - and "which may fire now" is `canFire` over the ids it knows. What is left is self-description, which is a post-1.0 theme designed as a whole (P5); a third of it kept in 1.0 would be a partial API to live beside the real one. |
| C7 | Duplicate entry points are removed. | `StateMachine.executeTransition(...)` (both), and the no-argument `defineStateMachine()` with `forEntityType(...)`. The firing API itself is in 4.4. |

### 3.1 Transitions leaving several states (G2)

"Cancel" is the typical case: one piece of work, one target, several states it may start from. Today it is one transition per source state, each repeating the body or referencing one registered operation, plus a shared trigger so the host can fire it without knowing the state.

```java
// today
.manualTrigger("cancel", t -> { })
.transition("active-to-cancelled", "active", "cancelled", t -> t.addTrigger("cancel").run("cancel-flow"))
.transition("suspended-to-cancelled", "suspended", "cancelled", t -> t.addTrigger("cancel").run("cancel-flow"))

// after
.transition("cancel", List.of("active", "suspended"), "cancelled", t -> t.manualTrigger("cancel").run("cancel-flow"))
```

```yaml
transitions:
  - id: cancel
    from: [active, suspended]      # a string or a list
    to: cancelled
```

It stays one transition: one id, one body, one set of conditions and listeners. `Transition.getSourceStateId()` on a listener's or a condition's view, and on `TransitionResult`, reports the state this execution actually left. Shared triggers stay as they are - they are still what is needed when the bodies differ per source - and the rule "one trigger may not sit on two transitions leaving the same state" counts every source.

| Alternative | Verdict | Reason |
| --- | --- | --- |
| An "any state" form (`from: "*"`, `transitionFromAny(id, target, ...)`) | Not offered for now | It has to decide whether "any" includes the target itself and terminal states, and a state added later silently gains a transition |
| `transition(id, target, cfg)` with `t.from("a", "b")` inside | Rejected | The sources stay in the header, as in YAML |

## 4. Other decisions

| # | Decision | Notes |
| --- | --- | --- |
| C2 | Disabling global listeners is removed; async listeners stay. | `disableGlobalListener(s)` / `disableAllGlobalListeners` on every owner, `GlobalListenerDisables`, the filtered-globals index and the YAML key go. A listener's def keeps `using` and `withAsync`. |
| C3 | Names and descriptions are dropped from every entity, in both DSLs. | States, transitions, triggers, actions, listeners and the state machine itself keep an id; the machine also keeps `version`, which is logged on build and swap. A YAML document is documented with comments. Adding the keys back later is additive, removing them after 1.0 would not be. |
| C6 | Definition sources are trimmed. | One symlink rule (a link is followed only when it stays under the root), `CompositeDefinitionSource` becomes first-found-wins without prefixes, `DefinitionResource` loses `lastModified` / `etag` until a reload watcher exists to read them. |
| G7 | A bean resolver hook for `@name` in expressions. | 4.1. |
| A1 | `ActionDef` becomes self-typed. | `StepDef`, `OperationDef` and `ChoiceDef` stop redeclaring 11 methods each to narrow a return type. |
| A2 | `ConditionDescriptor` moves to `core.impl`. | It appears in no public signature. `Preconditions` stays in `core`: public records in `core.action`, `core.state`, `core.transition` and `core.logging`, and the `transflux-yaml` module, call it, so it would be public wherever it lived. |
| A3 | `commons-lang3` is dropped; `spring-expression` becomes optional in the core module. | Core never uses `commons-lang3`, and `transflux-yaml` has one call (`TypeUtils.getTypeArguments` in `TypeArguments`). A definition which declares an expression with `spring-expression` absent is refused at the declaring call with a message naming the missing artifact. `transflux-yaml` keeps it as a normal dependency. Needs a spec which runs the core without Spring on the classpath, otherwise this will silently rot. |
| S1 | Trivial consistency fixes. | `ActionKind` gains `CHOICE`; "composite" disappears from public JavaDoc and messages; `operation` / `choice` registrations get the untyped form `step` already has. |
| S2 | API renames: bare trigger verbs on a transition, `execute(transitionId)`, `TransitionResult` as a record, `compensationRoutes:` in YAML. | 4.4. |
| C10 | `forContext` is removed. | `forContext(Class<C>, scope -> ...)` and `ContextScope` go; a registration declares its context through the typed flat form. All the block saved was repeating the class literal across a group, YAML has no counterpart (a document writes `context:` per registration), and a group of related registrations is a library method attached with `include(...)` (4.2). |
| S3 | An expression is an `Expression`, written `spel("...")`; one declared without an id is named by its text. YAML's key is `spel:`, and `predicate:` folds into `class:`. | 4.6. |
| A4 | The build pipeline is split by responsibility, as the last item of the phase. | 4.5. |
| P1 | No `MetricsCollector` SPI, no `TransfluxConfiguration`, no flow labels. | Micrometer listeners replace it: an optional module built on the transition and action listeners, as the first 1.x addition. 1.0 ships without a metrics module, and the sample's `PATTERNS.md` carries a short hand-written Micrometer listener as the proof that the listeners are enough. |
| P3 | No `ComponentRegistry` and no registration annotations; a Java library is a method, attached with `include(...)`. | 4.2. |
| P4 | The Spring module is a two-bean starter; no `@EnableTransflux`, no bean discovery. | 4.3. |
| P5 | Self-description is a post-1.0 theme. | The machine describing its states, transitions, triggers and action tree as one read-only model, for debugging, auditing, diagrams and startup checks. Recorded in `todo.md`. |
| P2 | Four flow-control themes are post-1.0. | Async/await with parallel sub-operations, deferred tails on operations, and the concurrency rework with rejection policies (all 2.5); a `when:` guard (2.6). All are additive and are recorded in `todo.md`. |

### 4.1 Bean resolver for `@name` (G7)

The hook is a plain function, so no Spring type appears in the public API and it works with `spring-expression` optional (A3):

```java
// core
StateMachineDef<T> withBeanResolver(Function<String, Object> resolver);

// a Spring host, Java DSL
Transflux.defineStateMachine(Subscription.class)
    .withBeanResolver(applicationContext::getBean)

// a Spring host, YAML: the loader hands it to the definition, as it does the class loader
YamlDefinitionLoader.builder(source)
    .withComponentFactory(applicationContext::getBean)     // class: keys become beans
    .withBeanResolver(applicationContext::getBean)         // @name in expressions
    .build();
```

Inside, the per-build `SpelConditionEvaluator` sets a `BeanResolver` on its prototype context which calls the function; the loader's own `Expressions` (the state resolver and applier, the values of `input:` and `output:` blocks) does the same on its prototype. Without a resolver `@name` fails at first evaluation, as it does today. A non-Spring host can pass a `Map::get`.

An unknown bean name is not checked at build: the expression is only parsed, not analysed, and the resolver may be lazy.

### 4.2 Component libraries on the Java side (P3)

A library is a bundle of components declared once and used by several state machines; YAML has it through imports. On the Java side it is a method which takes the definition and registers into it. It covers every kind of component, because it is the DSL itself, and the same method serves a YAML root: the loader returns a definition which is not built yet, and ids are resolved at build.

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
    ...

// a YAML root referencing ids the Java library registers
loader.load("offer.transflux.yml", Offer.class)
    .include(EscrowComponents::register)
    .build();
```

The only addition is `include(Consumer<? super StateMachineDef<T>>)`, which is sugar to keep the chain unbroken. In a Spring application the library class is a bean with its collaborators injected, and `register` is an instance method.

| Alternative | Verdict | Reason |
| --- | --- | --- |
| The annotation registry of `requirements.md` §4.1.3 (`@RegisterStep`, `@RegisterCondition`, ...) with a process-wide `ComponentRegistry` | Rejected | A second declaration vocabulary which covers 4 of 7 component kinds - it can't express operations, choices and triggers - and needs a process-wide registry parenting every machine's root |
| Discovery: every library bean registers itself on every machine of a matching entity type | Possible post-1.0 theme | Which library goes into which machine is a decision someone should write down. Recorded in `todo.md` with bean autodiscovery (4.3) |

### 4.3 Spring integration (P4)

- The Spring module is a small starter, `transflux-spring`. Its auto-configuration provides two beans: a `ComponentFactory` backed by the application context, and a `YamlDefinitionLoader` preconfigured with that factory, the bean resolver (4.1) and a classpath source.
- The Java DSL needs no support, only documented wiring: a `@Bean StateMachine<T>` method which passes its beans to the DSL, and a library bean attached with `include(...)` (4.2).
- Phase 6 §6.1 is reduced to this.

What a Spring host needs, and what serves it:

| Need | What serves it | Framework support required |
| --- | --- | --- |
| Components with injected collaborators, Java DSL | The host writes a `@Bean StateMachine<T>` method and passes its beans to the DSL | None |
| Components named by `class:` in YAML | `ComponentFactory` backed by the context | A one-line factory (`context::getBean`, or `AutowireCapableBeanFactory::createBean` for classes which are not beans) |
| `@name` in expressions | The bean resolver hook | The hook |
| Shutting the pool down | `StateMachine` is `AutoCloseable`; Spring calls `close()` on a `@Bean` at shutdown by itself | None |
| Settings from `application.yml` | There is no process-wide setting left after P1 | None |

| Alternative | Verdict | Reason |
| --- | --- | --- |
| `@EnableTransflux` | Rejected | Transflux has no infrastructure beans, so there is nothing to switch on |
| A properties-bound `TransfluxConfiguration` | Rejected | No process-wide setting is left to bind |
| Profile-aware configuration | Rejected | Spring's own profiles already decide which `@Bean` methods and which documents are used |
| Bean autodiscovery: every bean implementing `Step` is registered under its bean name | Possible post-1.0 theme | Its open ends are which machine a bean goes to, how its context type is declared and what its id is. Recorded in `todo.md`, to be explored again then |

### 4.4 API consistency (S2)

**Triggers on a transition are declared with bare verbs.** Every other declaring verb is bare (`step`, `preCondition`, `onStart`), and the state machine registers triggers as `manualTrigger` / `eventTrigger` / `dataTrigger`.

```java
// today                                             // after
t.addTrigger("cancel")                               t.trigger("cancel")
t.addManualTrigger("approve")                        t.manualTrigger("approve")
t.addManualTrigger("approve", m -> ...)              t.manualTrigger("approve", m -> ...)
t.addEventTrigger("paid", "PAYMENT_CONFIRMED")       t.eventTrigger("paid", "PAYMENT_CONFIRMED")
t.addEventTrigger("PAYMENT_CONFIRMED")               (removed: one argument serving as both ids)
t.addDataTrigger("overdue", d -> ...)                t.dataTrigger("overdue", d -> ...)
```

**Firing by transition id is `execute`.** `transitionTo(target, transitionId)` took two arguments where the id alone determines the target, and its `(String, String)` form sat beside `(String, Object)`, so a `String` context was read as a transition id.

```java
// today                                             // after
e.transitionTo("active")                             e.transitionTo("active")
e.transitionTo("active", ctx)                        e.transitionTo("active", ctx)
e.transitionTo("active", "trial-to-active")          e.execute("trial-to-active")
e.transitionTo("active", "trial-to-active", ctx)     e.execute("trial-to-active", ctx)
sm.executeTransition(entity, "active")               (removed, C7)
```

**Values are record-style; catalog views and defs keep `get*`.** `TransitionResult` becomes a record - `success()`, `error()`, `executedPath()`, ... - as the listener payloads and `ProcessResult` already are, so a listener writes `execution.result().error()` in one style. Its six public static factories are called by the framework only. `State`, `Transition` and `Trigger` stay `getId()`.

**The YAML key for compensation routes is `compensationRoutes:`.** `errorHandling:` handled nothing; it holds the `exception` / `compensation` pairs of 2.7.

| Alternative | Verdict | Reason |
| --- | --- | --- |
| Everything `get*`, the payload records and `ProcessResult` included | Rejected | One style, but records with hand-written getters |
| Leave the three accessor styles | Rejected | A listener mixes two of them in one expression |
| `compensations:` for the YAML key | Rejected | One letter away from the fallback key `compensation:` beside it |

### 4.5 Build pipeline structure (A4)

- The build is split by responsibility with no logic change, as the last work item of the phase, when the full DSL scope has emerged and the cuts of section 2 have removed code from both classes.
- A per-build context follows the split: a `BuildContext` carries what the build hooks used to find on the defs, and the one-build-at-a-time rule goes.
- `ExecutingTransitionImpl` is renamed `LiveExecution` in the split: since item 24 it implements no interface and is one execution's state - entity, context, executed path, nesting and compensation stacks - plus `runAction`, the engine's core.

Nothing here changes behaviour or the public API. It is done before Phase 6 because the hardening lands on top of whatever shape the build has.

What is wrong, with sizes and line numbers as of Phase 5 - M2 (2.3) removes the scope parts of it (`scopeRegistry`, `bindCompositeScopes`, `flattenCompositeScopes`):

- `StateMachineDefImpl` is 2,804 lines doing three jobs: capturing the DSL (registrations and the 24 global hooks), validating (about 1,000 lines of `check*` between lines 1612 and 2700), and orchestrating the build.
- `StateMachineSnapshot` is 1,417 lines doing four: binding in its constructor (lines 149-630, in an order its own comment calls load-bearing), listener notification (632-960), the execution engine (966-1220) and trigger dispatch in `EntityBindingImpl` (1224-1417).
- The build goes back and forth between the two: the def validates, constructs the snapshot, whose constructor calls back into `def.bindCompositeScopes`, `def.buildBoundOperations`, `def.bindDeferredMembers(this)`, `def.flattenCompositeScopes()`, after which the def validates again.
- Build products are stored on the definition objects: `ActionDefImpl.scopeRegistry`, `.listenerBinder`, `.conditionEvaluator`; `OperationDefImpl.executor`; `ChoiceDefImpl.executor` and `.boundConditions`; `StateMachineDefImpl.listenerBinder`, `.conditionEvaluator`, `inlineMemberContexts`. `buildSnapshot` seeds two of them onto every def and nulls them in a `finally`. This is where the documented restriction "one definition object is built by one thread at a time" comes from.

The split: a `DefinitionValidator` takes the `check*` block out of the def; the snapshot keeps the data and the lookups and hands execution to a `TransitionEngine`, notification to a `ListenerNotifier`, and its inner `EntityBindingImpl` - every host entry point, the trigger scan included - becomes a top-level class. Methods move and nothing is rewritten, so the specs change only where they construct a `LiveExecution`.

| Alternative | Verdict | Reason |
| --- | --- | --- |
| Leave it | Rejected | Phase 6 hardening would land on two classes doing seven jobs |
| The split before the action-model series | Rejected | It would move code which that series deletes |
| A per-build context now: a `BuildContext` owns what is stored on defs, the build hooks take it as a parameter, and the one-build-at-a-time rule goes | Done after the split | It touched every build hook on `ActionDefImpl`, so it waited for M2 to remove the scope registry and for the split to settle the classes |
| A compiler over immutable defs: the build hooks leave the defs and become one pass over the sealed def types | Rejected | Large and risky, and little a host would notice |

### 4.6 Expressions (S3)

- In Java an expression is an `Expression`, a final class in `core.condition` built by a static factory named after its language: `spel("...")`. Every position taking one takes it in place of a `String`, in the id-less and the id'd form alike.
- The `*Expression` method names go: `preConditionExpression`, `postConditionExpression`, `conditionExpression`, `repeatWhileExpression` and `filterExpression` become `preCondition(Expression)`, `postCondition(Expression)`, `condition(Expression)`, `repeatWhile(Expression)` and `filter(Expression)`. The `(String id, String expression)` forms and the `condition(id, [Class,] String)` registrations take an `Expression` too.
- An expression declared in place without an id is named by its text, in a log line and on `TransfluxConditionException`. It takes part in no id check: the same expression twice in one list is one condition written twice, and refusing it would only make authors respell it (`a > 0`, `a >= 1`).
- `ExpressionIdDerivation` and `structuralPath()` go. The derived id `expr-<hash>` named nothing, and since item 26 an in-place condition id is unique only within its list, so the path it hashed bought nothing.
- In YAML the form key `expression:` becomes `spel:` wherever it sits - a condition, a filter, a state resolver or applier - and `id:` stays optional on an inline one. `predicate:` folds into `class:`, the loader choosing the form by the interface the class implements, as it already chooses between a `BiPredicate` and a `Predicate`.

```java
t.preCondition(spel("#context.amount > 0"))                 // named by its text
t.preCondition("has-funds", spel("#context.amount > 0"))
e.filter(spel("#event.amount > 100"))
def.condition("vip", Ctx.class, spel("tier == 'VIP'"))
```

```yaml
preConditions:
  - spel: "#context.amount > 0"
  - id: has-funds
    class: com.example.HasFunds        # a Condition, a BiPredicate or a Predicate
```

`Expression` names no Spring type, so it is usable with `spring-expression` absent (A3); the text is still parsed at the def call. Another language would be one more factory and one more YAML key beside `class:` and `spel:`, with no signature changed. Nothing of that is built: no language field, no evaluator SPI.

| Alternative | Verdict | Reason |
| --- | --- | --- |
| Every condition carries an id; the id-less forms go (S3 as first written) | Rejected | It costs an id at every one-off condition to fix a fault of the derivation, which one line fixes |
| Shorter names, `*Expr` | Rejected | Still a second name at every position |
| A string starting with `#` or `@` is an expression | Rejected | `!#context.flag`, `(#a or #b)`, `T(Foo).bar()` and a root-relative `amount > 0` start with neither; the string's content would pick the overload, invisible to javac |
| A bare string is an expression, `ref("id")` for a reference | Rejected | References are the reuse path and the YAML scalar form |
| A `Spel` type in the signatures | Rejected | Another language would add an overload at every position |
| `Expression` only for the id-less forms, `(String, String)` kept | Rejected | Expressions spelled two ways, and the two strings of `preCondition(id, expression)` swap silently, as `transitionTo(String, String)` did (S2) |
| A language field or an evaluator SPI now | Not built | No second language exists; both are additive |
| Keep `expression:` in YAML | Rejected | Java says `spel`, and a second language's key sits beside `class:` and `spel:` |

## 5. Edits owed to other documents

| Document | Edit | When |
| --- | --- | --- |
| `todo.md` | The post-1.0 themes of P2 are recorded already. Phase map row for 5b; the 1.0 contract summary loses `ComponentRegistry` and `MetricsCollector`; the post-1.0 observability theme names the Micrometer listener module in place of a `MetricsCollector` implementation | Done with the commit which added this document |
| `docs/roadmap/phase-6-integration-release.md` | §6.1 per 4.3; §6.2 reduced to what `ComponentFactory` already is; §6.3 loses the `MetricsCollector` SPI, its hook points and the flow labels (P1); the carried finding on catch seams stays | Done with work item 22 |
| `docs/design/contracting-sample.md` | §5.1 already describes G3's pattern; §5.5 loses its rejection policies, and its forks become the transition's tail (2.5); the rows for lexical visibility and for an inline declaration with its own context go (2.3); §5.6 loses the disable rows; §6 and §7 lose the provisional rows which P1, P3 and P4 remove; any row which reads the trigger catalog goes (C9); the `Offer.extended` exit listener is now correct under G4 | Done with work item 22 |
| `requirements.md` | §4.1.3, §4.10 and §6 describe APIs which will not be built; each decision rewrites its own sections | With each work item; §4.10 and §6 with work item 22 |

## 6. Work items

Size: S - under a day, M - one to three days, L - more. The sizes of 23-27 are estimates made before reading the code they touch.

### 6.1 Independent of the action model - any order

| # | Item | Size | Depends on | Status |
| --- | --- | --- | --- | --- |
| 1 | C7: remove `executeTransition`, no-arg `defineStateMachine()` / `forEntityType` | S | - | done |
| 2 | A3: drop `commons-lang3`; `spring-expression` optional in core, with a no-Spring spec | M | - | done |
| 3 | A2: `ConditionDescriptor` (and `Preconditions`, if possible) out of the public packages | S | - | done |
| 4 | C3: names and descriptions removed everywhere; schema and corpus follow | M | - | done |
| 6 | C6: definition sources trimmed | S | - | done |
| 7 | G5: typed transition rejects a `null` context | S | - | done |
| 8 | G4: state exit notified once the new state is applied | S | - | done |
| 9 | G1: `canFire` / `canTransitionTo` / `availableTransitions` | M | 7 | done |
| 10 | G3: the pattern documented in `requirements.md` §2.5 | S | - | done |
| 11 | S1: `ActionKind.CHOICE`, vocabulary, untyped `operation` / `choice` | S | - | done |
| 13 | G2: transitions leaving several states | M | - | done |
| 14 | C2: global-listener disables removed; listener defs reduced to `using` + `withAsync` | M | 4 | done |
| 15 | C4 (2.7): routes without guards, the failure passed to `Compensation`, a shadowed route refused at build | M | - | done |
| 17 | G7: bean resolver hook | S | 2 | done |
| 18 | P3 (4.2): `include(...)` on `StateMachineDef` | S | - | done |
| 19 | S2 (4.4): bare trigger verbs on a transition, `execute(transitionId)`, `TransitionResult` as a record, `compensationRoutes:` | M | 15 | done |
| 22 | Phase 6 and sample documents edited per section 5 | S | - | done |
| 28 | C9: the trigger catalog removed; the specs which read a registration's result through it (11 files, 45 uses) get another observable | M | - | done |

### 6.2 The action model - one series, in this order

Each item removes surface the next one would otherwise have to edit; 27 is the only addition and comes after 12, so its condition forms are declared once on a self-typed `ActionDef` rather than redeclared on `StepDef`, `OperationDef` and `ChoiceDef` to narrow their return type. 31 follows it, so the loop's expression forms are respelled with the others.

| # | Item | Size | Depends on | Status |
| --- | --- | --- | --- | --- |
| 24 | M1, M7 (2.2): a step is a leaf - `ExecutingTransition` goes, `execute` takes the read-only `Transition`, the no-argument `withAsyncPool()` goes; `Action` is renamed `Step` in the same series, so each implementation is touched once | L | - | done |
| 23 | C8 (2.5): `asyncActions` on a transition, in both DSLs; the `fork` verbs, the per-member `forked` flag and the action-def policy go | L | 24 | done |
| 5 | C5 (2.5): the rejection policy removed altogether - `AsyncRejectionPolicy`, its setters, YAML `onRejection:`, the blocking handler and its checks; a refused submission runs on the submitting thread. YAML `async:` with no value is still refused as "write `async: {}` for the default pool", though since item 24 the block only sizes a pool: reword or accept it, with the schema's `config` description and `requirements.md` §3.8 | M | 23 | done |
| 16 | C1 (2.3): in-place declarations lose their own-context shapes; `? super C` on the in-place instance form | M | 23 | done |
| 25 | M3, M6 (2.4): the mapping sees the entity and the context; the write-back is a second function at the call; registered mappers go; YAML `input:` / `output:` blocks, or `mapper:` naming a class | M | 16 | done |
| 26 | M2 (2.3): in-place declarations are referenced by nothing - the per-container scopes, the scope stack, `flatten()` and the choice's scope go; an in-place action id is unique under its parent path, an in-place condition id within its list, and neither claims the shared namespace; a choice matching nothing reports its path; the `build.registry` logger is removed, its one line moved to `build.validation` (that last commit is in the working tree, held for review) | L | 24, 16 | done |
| 12 | A1: self-typed `ActionDef` | S | 4, 14, 15, 24-26 | done |
| 29 | In-place listener ids: an in-place listener is referenced by nothing - a one-argument hook reaches registrations only, an in-place id is unique within its hook's list and claims nothing state-machine-wide, and a hook holding one id twice is refused at the call; a listener serving several hooks is registered, or declared at each. Owner-scoped ids which keep the references are rejected, as an owner's in-place id would shadow a registration | S-M | 26 | done |
| 30 | Messages name an action declared in place by its position: every build or declaration message naming an action def, a branch or a member list as its owner - listener attachment (one id twice at a hook included), `SiblingIds`, compensation routes, a choice's shape, an empty operation, a step without `using`, a listener declared in place without one (now refused at the declaring call, as its JavaDoc promised) - names it by its position (`transition 't' > step 'a'`) rather than its label, which repeats once in-place ids do; an id-less branch expression derives its id from the choice's structural path (`transition:t/choice:c:branch[i]`), so two in-place choices of one id no longer derive one condition id. A def holds its parent from construction, since the declaring-call rejections precede any bind pass, and `checkRefs` / `bindMembers` read the position from it rather than threading a label | S | 26 | done |
| 27 | M5 (2.6): `repeatWhile` / `while:` on any declared action, with `maxIterations` | M | 12 | done |
| 31 | S3 (4.6): an expression is an `Expression` built by `spel(...)` at every position, the `*Expression` names and the `(String, String)` forms going; an id-less one is named by its text, and `ExpressionIdDerivation` and `structuralPath()` go. Then YAML: `predicate:` folds into `class:`, and `expression:` becomes `spel:`; schema, corpus and `requirements.md` follow. Three commits | M | 27 | done |
| 32 | C10: `forContext` and `ContextScope` removed, with `ContextScopeImpl` and its guarded def kind; the specs registering through a scope move to the typed flat forms | M | 31 | done |

### 6.3 Last

| # | Item | Size | Depends on | Status |
| --- | --- | --- | --- | --- |
| 20 | A4 (4.5): the build pipeline split by responsibility, `ExecutingTransitionImpl` renamed `LiveExecution`; a per-build context then carries what the build stored on the defs | M | everything above | done |

There is no item 21: deleting `flatten()` is part of 26.

## 7. Open questions

None.
