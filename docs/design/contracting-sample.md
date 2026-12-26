# Contracting Sample Application

Work items and their ordering against Phase 6 live in [docs/roadmap/contracting-sample.md](../roadmap/contracting-sample.md). `requirements.md` is the spec the sample is written against; where this document and the spec disagree, the spec wins and this document is stale.

## 1. Summary

**Problem.** The Spock specs prove each primitive in isolation. Nothing shows how they compose in application code, and nothing exercises the two DSLs the way a host would — end to end, in one domain, from outside `core.impl`. `JavaDslSurface` proves every call shape compiles; it does not prove the shapes read well together.

**Decision.** Two unpublished Maven modules ship in this repository: `transflux-examples-contracting` (plain Java, both DSLs) and `transflux-examples-contracting-spring` (the Spring sibling). Four state machines over a generic contracting domain — `Proposal`, `Offer`, `Contract` in three variants, `Milestone` — each written in the Java DSL and in YAML, with a parity spec per machine. A `PATTERNS.md` cookbook at the module root is the primary reader-facing artifact; the code is its proof.

**Timing.** The sample starts once Phase 5c has shipped and runs interleaved with Phase 6. It has two jobs in that period: demonstrate the 1.0 surface, and be the last ergonomics review of both DSLs before the API sign-off in §6.9. A friction point found while writing the sample is a finding against the core, fixed there, not worked around here.

**Provisional surface.** One 1.0 feature is Phase 6 work: the Spring starter (Phase 6 §6.1). It is showcased too, marked *provisional* in §6 and isolated in the Spring module per §7, and the sample's design for it is an assumption to be replaced, not a constraint on Phase 6.

## 2. Goals and Non-Goals

1. **Every item of the 1.0 contract** (`todo.md`, "1.0 contract summary") is exercised somewhere; §6 is the reverse index.
2. **Blessed patterns.** Each decision point a host faces has a canonical example and, where a real alternative exists, a contrasting one, explained in `PATTERNS.md`.
3. **Failure handling carries the weight.** The majority of transitions and specs are non-happy-path: compensation, routed compensation, post-condition rejection, no-match, funding failure, a retry that runs out, disputes, a failing member of a transition's async tail.
4. **Both DSLs, same behaviour.** Every machine exists in Java and in YAML over the same component classes, with a parity spec.
5. **A regression suite for the public API.** The sample builds in CI on every change; a core change that breaks it is a breaking change.
6. **DSL feedback before 1.0.** Findings are recorded in the roadmap file and resolved in the core.

| Non-goal | Reason |
| --- | --- |
| A real product | In-memory stores, faked escrow and notification services, no UI, no auth |
| Platform attribution | Vocabulary is generic contracting language |
| A published artifact | Not deployed to Maven Central; versions track the core exactly |
| Domain comprehensiveness | The domain models what a framework feature needs and nothing else |
| Persistence, distribution, real integrations, benchmarks | Post-1.0 themes, or not what a teaching sample is for |

## 3. Domain

Two parties, **client** and **provider**, coordinate paid work.

| Term | Meaning |
| --- | --- |
| **Proposal** | A provider's response to a posted job. |
| **Offer** | A client's formal offer to engage a provider: terms, contract type, funding intent. |
| **Contract** | The engagement. Three variants: fixed-price, hourly, milestone-based. |
| **Milestone** | A unit of work within a milestone-based contract. |
| **Escrow** | Funds held against an offer, contract or milestone. A field on the parent entity, not a machine. |
| **Dispute** | A contested submission. A state of the fixed-price and hourly `Contract` and of `Milestone`, not a machine. |
| **Release** | Transfer of escrowed funds to the provider. |

## 4. State Machines

### 4.1 `Proposal`

`draft` → `submitted` → (`accepted` | `declined`); `draft` | `submitted` → `withdrawn`.

The smallest machine, and the one a reader starts with.

- Lambda `StateResolver` / `StateApplier` over a single enum field — the canonical enum pairing.
- Manual triggers `submit`, `accept`, `decline`, fired with `entity(p).fire(id)`; `ProposalService` asks `canFire(id)` first.
- **A transition leaving several states**: `withdraw` is one transition from `draft` and `submitted`, so the host fires it without knowing the state.
- `withdraw` declares `Void.class` context and runs the shared `record-activity` step, which receives a `null` context (§5.4); `submit` takes a `SubmissionContext`.
- Pre-conditions in the predicate form (`Predicate<T>`) and the inline expression form, the latter named by its text.
- A state entry listener on `submitted` publishing a domain event, declared `withAsync()`.
- `withExecutionLogging(...)` with an entity label.

Failure surface: pre-condition rejection (`onRejected` is notified and nothing else, nothing is drained), firing a trigger from the wrong state, a non-null context against `Void`.

### 4.2 `Offer`

`draft` → `extended` → (`withdrawn` | `declined` | `accepted`); `accepted` → (`funded` | `funding-failed`); `funding-failed` → `funded`; `funded` → `contract-created`.

The compensation machine.

- Resolver and applier written as **classes**: the state derives from `status` plus `fundingStatus`, and the applier writes both.
- `fund` (context `FundingContext`) is one transition from `accepted` and `funding-failed` to `funded`, and runs the registered operation `fund-escrow`. Funding again after a failure is the same work with the same target, so it is not a second transition.
- `fund-escrow` is written against `EscrowContext`, and `fund` reaches it through a `ContextMapper` class, `EscrowFromFunding`: its `mapTo` builds the `EscrowContext` from the offer and the `FundingContext`, its `mapFrom` writes the reservation id back. Members: `reserve-escrow`, `capture-funds`, `record-ledger-entry`; `notify-parties` runs in the transition's async tail.
- Pre-condition `no-pending-reconciliation` on `fund`: an offer whose last attempt ended with an unknown outcome is not funded again until the host has reconciled it.
- Post-condition `is-fully-funded` on `fund`; a rejection drains the stack like any other failure.
- Retry and compensation per §5.1.
- `create-contract` (`funded → contract-created`, context `SettlementContext`) fires on the event trigger `escrow-settled`, filtered on `#event.offerId == id`. The trigger's mapping builds the `SettlementContext` from the payload, `input:` in YAML, so `OfferService` calls `processEvent("ESCROW_SETTLED", payload)` and passes no context. The body creates the `Contract` and places its initial state — the host owns initial-state placement.
- A state exit listener on `extended` recording how long the offer waited for an answer. It only observes: a listener's failure is swallowed, so a change to the entity made there could be lost with nobody told.

Failure surface: insufficient funds, an escrow provider that stays unavailable through every attempt, an escrow provider error with an unknown outcome, post-condition rejection after a successful capture, a filter that passes nothing (`ProcessResult.fired()` is `false`).

### 4.3 `Contract`

Common: `active` → `cancelled`. The review state, disputes and completion are the variant's.

| Variant | Review state | Disputes | Completion |
| --- | --- | --- | --- |
| Fixed-price | `submitted`; `submitted → active` on a revision request; `submitted → cancelled` | `submitted → disputed` | `approve`, `submitted → completed`: releases the single escrow lump |
| Hourly | `period-in-review`; `active → period-in-review` on a work-log submission; `period-in-review → active` releases the period; `period-in-review → cancelled` | `period-in-review → disputed` | `close`, `active → completed`: a manual trigger, refused while an approved entry is unreleased; refunds what escrow is left |
| Milestone-based | none — milestones carry the work | none — they live on `Milestone` | `complete`, `active → completed`: the event trigger `milestone-settled`, filtered on every milestone being settled |

Three machines over one entity class; the host picks the machine by `ContractType`. What they share is one component set (§5.3), which is the showcase for component reuse in both DSLs.

- **A shared trigger**: `cancel` is registered once, bare (`manualTrigger("cancel")`), and attached to `active → cancelled` and to the variant's review state → `cancelled`. The bodies differ — from review, the pending submission is rejected first — so they are two transitions, and the host fires `cancel` without knowing the state.
- **Two triggers on one transition**: `release-period` (`period-in-review → active`, context `ReleaseContext`) carries the manual `approve-period`, which the host fires with a `ReleaseContext`, and the data trigger `auto-release`, gated on the review window having elapsed, whose mapping builds one from the contract through a `ContextMapper` class. `processDataChange()` takes no context.
- **A trigger with no mapping**: `complete` declares no context, so `milestone-settled` needs none and the transition runs with `null`.
- **Dispute resolution** (`disputed` → (`resolved-completed` | `resolved-cancelled`)) is two transitions, since a transition has one target. They carry no trigger: `ContractService` asks `canExecute(id, ctx)` and calls `execute(id, ctx)`. Each runs a `choice` that selects the *work*: `resolve-for-provider` branches on full release / split payout, with `withNoMatchBehavior(ERROR)` and no default; `resolve-for-client` has a default branch.
- **Nested declarations**: the `approve` body declares an operation in place, with a step inside it.
- **A loop**: the hourly `settle-period` operation repeats `release-next-entry` while the period has an unreleased approved entry (`repeatWhile`, with `withMaxIterations` set far above any real period, as the guard against a cursor that never advances); each iteration captures its own compensation.
- **The async tail** per §5.5; **listeners** per §5.6; **hot-swap** per §5.7.
- The reentrancy guard and the ban on driving the machine from its async work are negative-path specs here.

Failure surface: a dispute with no matching branch (`TransfluxNoMatchException`), cancellation with unreleased escrow, a cancellation cascade that stops halfway (§5.2), a release post-condition rejecting, a data-trigger tick that matches nothing.

### 4.4 `Milestone`

`defined` → `funded` → `submitted` → (`approved` → `released` | `revision-requested` → `submitted` | `disputed` → (`approved` | `cancelled-refunded`)); `funded` | `submitted` | `revision-requested` → `cancelled-refunded`.

- `defined → funded` reuses `fund-escrow` through a second mapping, from the milestone's funding context — the same operation, a different caller's context, which is what call-site mapping is for. It carries the same pre-condition, `no-pending-reconciliation`, since a milestone whose funding ended with an unknown outcome stays `defined` and could otherwise be captured twice.
- `revision-requested → submitted` is a legitimate re-entry of an earlier state.
- `refund` is one transition from the three states in which escrow is held and nothing is owed yet. The contract's cancellation fires it (§5.2). A `defined` milestone holds no escrow, unless it awaits reconciliation, which `cancel` refuses (§5.2), and an `approved` one is owed to the provider, so it leaves neither.
- LIFO compensation *within* `fund` and within `release`. Compensation belongs to one transition's execution; a failure in `submit` does not unwind `fund`, which committed earlier. `PATTERNS.md` says so explicitly, since Saga vocabulary suggests otherwise.
- The dispute path reuses the conditions registered for `Contract`.
- Settling a milestone (`released` or `cancelled-refunded`) notifies the parent contract per §5.2.

Failure surface: a compensation that itself fails mid-drain — it is reported on `TransitionResult.compensationFailures()`, its action stays on `compensatedPath()`, and the rest of the stack still runs — partial revision cycles, a disputed milestone under an active contract.

## 5. Cross-Cutting Designs

### 5.1 Funding Failure: a Loop Retries, Routes Pick the Rollback, the Host Picks the Next State

**The retry is a loop.** `capture-funds` repeats while the capture is pending, at most three times (`repeatWhile("capture-pending")`, `withMaxIterations(3)`). The step decides what is worth another attempt:

| `capture-funds` meets | It | The transition |
| --- | --- | --- |
| `EscrowProviderException`, outcome known: nothing was captured | logs and swallows it, so the loop goes round again | goes on; after the third attempt it fails with `TransfluxIterationLimitException` |
| `EscrowProviderException`, outcome unknown | lets it propagate, since another attempt could capture twice | fails |
| `InsufficientFundsException` | lets it propagate, since another attempt would not help | fails |

Its compensation, refunding the capture, is captured once per attempt and every one of them runs, so it is idempotent: keyed by the capture id in the context, and doing nothing when there is none. There is no backoff: resilience patterns are post-1.0.

**The routes.** A failed `fund` drains the stack. `reserve-escrow` picks its rollback from the failure that ended the transition, whether a later action threw it or `reserve-escrow` itself, since its compensations are captured before it runs:

| Channel on `reserve-escrow` | Answers for | Rollback |
| --- | --- | --- |
| `forException(EscrowProviderException.class, ...)` | a provider error from the reservation itself, or an unknown outcome from the capture | reads `isOutcomeUnknown()` off the failure: when unknown, flags the entity for reconciliation under the provider reference the failure carries, rather than release something that may be in use; otherwise releases the reservation |
| `forException(TransfluxIterationLimitException.class, ...)` | a provider still unavailable after every attempt | queue the release for later, since calling the provider now would fail too |
| `withCompensation(...)` | everything else: insufficient funds, a post-condition rejection | release the reservation now |

Releasing does nothing when the context holds no reservation id, because `reserve-escrow` may have failed before it made one.

`record-ledger-entry` uses the third channel, `getCompensation(entity, context)`, for a reversal of the entry whose id `execute` wrote into the context.

**The next state is the host's.** A failed `fund` leaves the offer where it was, with the failure on `TransitionResult`. Nothing inside the framework can move it to `funding-failed`: a transition has one target, and compensations and listeners run while the entity is still guarded against reentry. `OfferService` reads `result.error()`, and for `InsufficientFundsException` fires the manual trigger `mark-funding-failed` on `accepted → funding-failed`. It does so only when `result.sourceStateId()` is `accepted`: an offer that failed again from `funding-failed` is there already, and the trigger does not leave that state.

| Alternative | Verdict | Reason | Revisit when |
| --- | --- | --- | --- |
| The step swallows the failure, records the outcome on the entity, and data triggers route to `funded` / `funding-failed` | Contrast example in `PATTERNS.md`, not the primary | Shows data triggers well, but nothing throws, so it demonstrates no compensation at all | — |
| A listener on `onError` fires `mark-funding-failed` | Rejected | Reentrancy guard; and a listener's failure is swallowed, so a lost state change would be silent | — |
| A separate `retry-funding` transition from `funding-failed` | Rejected | Same body, same mapping, same target; one transition may leave both states | The two need different bodies |

### 5.2 Cross-Machine Coordination

Driving a *different* state machine from inside an action is permitted, from a transition's async tail included.

| Hand-off | Mechanism | Why |
| --- | --- | --- |
| `Offer` → `Contract` creation | a step in `create-contract` | The contract must exist or the transition must fail and roll back |
| `Milestone` settled → parent `Contract` | `MilestoneService`, after a successful result, calls `contractMachine.entity(c).processEvent("MILESTONE_SETTLED", milestone)` | The milestone's transition has already committed; a failure here is the contract's, and the host must see it |
| `Contract` cancelled → refund open milestones | `refund-open-milestones`, a step looping over the milestones holding escrow, firing each one's `refund` | Part of the cancellation's own outcome |

**A cascade that fails halfway is resumed, not undone.** Each `refund` is a transition of its own and has committed by the time the next one starts, so the contract's compensation stack cannot reach it, and the money is back with the client.

- The step reads each `TransitionResult` and throws on the first failure, naming the milestone; a failed result does not throw by itself. `cancel` fails and the contract stays `active`.
- Firing `cancel` again goes on from there, since a refunded milestone holds no escrow and is skipped.
- The step is the last member of the `cancel` body, so nothing after it can fail over refunds already made.
- `cancel` has a pre-condition refusing a contract with a milestone that is `disputed`, `approved` or awaiting reconciliation: the first has to be resolved, the second paid, and the third may hold captured funds although it is still `defined`, so the cascade would skip it.
- The step fires the milestone machine directly rather than through `MilestoneService`, whose report to the parent contract would reenter the `cancel` in flight and throw `TransfluxReentrancyException`.

| Alternative | Verdict | Reason |
| --- | --- | --- |
| A compensation which takes the refunds back and returns the milestones to their earlier states | Rejected | A reverse transition per state, and it can itself fail for lack of funds |
| A compensation which flags the contract as partly refunded | Rejected | The milestones' own states already say it |

The contrasting anti-pattern, shown and explained: reporting a settled milestone to its contract from a state entry listener. It works until it fails, and then nobody is told.

### 5.3 Shared Components and Contract Variants

| DSL | Sharing mechanism |
| --- | --- |
| YAML | Libraries `components/escrow.transflux.yml`, `components/disputes.transflux.yml`, `components/notifications.transflux.yml`, imported per the table below. |
| Java | `EscrowComponents.register(def)` and siblings — a method taking the definition, attached with `include(EscrowComponents::register)` (§4.1.3 of the spec). |

| Root | `escrow` | `disputes` | `notifications` |
| --- | --- | --- | --- |
| `proposal` | | | yes |
| `offer` | yes | | yes |
| `milestone`, `contract-fixed-price`, `contract-hourly` | yes | yes | yes |
| `contract-milestone` | | | yes |

`disputes` itself imports `escrow`, since resolving a dispute releases or refunds, so a root naming both is a diamond, which the loader reads once. The Java side has no counterpart: a library does not include another one, because registering a second instance under the same id is refused, and the machine includes each library it needs.

Components shared across entity types — the escrow set serves `Offer`, `Contract` and `Milestone` — are written against an interface the entities share (`Escrowed`) and registered as they are: registrations accept `Step<? super T, ? super C>` and its counterparts (Phase 5 §5.4).

Java variants are one method, `ContractMachines.define(ContractType)`, which registers the shared set and adds the variant's states and transitions.

### 5.4 Contexts and Mapping

| Shape | Where |
| --- | --- |
| Transition-declared context | `FundingContext` on `fund`, `DisputeResolutionContext` on the two resolution transitions |
| `Void` context | `Proposal.withdraw` |
| `Object`-typed component tolerating `null` | `record-activity`, which reads the entity and the transition's id and ignores the context; it receives `null` from `Proposal.withdraw` |
| A `ContextMapper` class with write-back | `EscrowFromFunding` at `Offer.fund` |
| A second mapping into the same callee, as two functions, `run(id, to, from)` | `Milestone.fund` → `fund-escrow` |
| A mapping building parameters, as a lambda | `run("notify-parties", ...)` in the tail of `Offer.fund`; `notify-parties` is registered against `Notification`, which carries all it needs |
| A `ContextMapper` class shared by two call sites | `ResolutionNotice`, building the `Notification` in the tails of the two dispute resolutions |
| A trigger's mapping | `escrow-settled` from the event, `auto-release` from the entity |
| An in-place step written against a wider context (`? super C`) | the `approve` body |
| YAML `input:` / `output:` blocks; `mapper:` naming a class | the YAML twins of the above |

### 5.5 Async Work: the Transition's Tail

Tail members are notifications, ledger mirroring and fraud-signal emission — work whose loss or lateness does not change the transition's outcome. A tail runs only once its transition has committed, on one worker in declaration order; each top-level member is its own unit, so a failed notification is logged and drained without costing the ledger mirror after it. Nothing in a tail gates anything, and nothing is cancelled. When the pool can't take the tail, it runs on the host's thread.

A transition has one context, so forking and sharing are shown on different transitions:

| A tail member's context | Where |
| --- | --- |
| Built by a mapping, whose `mapTo` runs at submission | `notify-parties`, everywhere |
| Forked: the transition's context implements `ForkableContext` | an in-place member of `approve`, whose `CompletionContext` is mutable |
| Shared on purpose: the transition's context is an immutable record | an in-place member of `resolve-for-provider`; the build warns, and the sample's logging configuration silences it |

The executor is shown both ways: a pool sized by the definition (`withAsyncPool(...)`, `config.async` in YAML) on the fixed-price contract, and one host executor shared through `withAsyncExecutor(...)` on the hourly one, which the host shuts down itself (§5.7).

### 5.6 Listeners and Logging

| Feature | Where |
| --- | --- |
| State entry / exit | `Proposal.submitted`, `Offer.extended` |
| Transition start / complete / error / rejected, branching on `firedBy`, which is `null` for a direct `execute` | `Contract` lifecycle audit |
| Action listeners on a def, firing at every call site | `capture-funds`' `onError` audit, reached from `Offer` and `Milestone`; a retry that runs out fails `fund-escrow` rather than `capture-funds`, whose attempts all returned |
| Registered listener attached to several owners, and globally | `audit-trail`: on `fund` and `create-contract` of `Offer`, and through the `onAny*` hooks of `Contract`. Never both on one machine, where it would be notified twice |
| One listener declared in place at each of an owner's four hooks under one id, a listener per hook | `fund` on `Offer` |
| `onAny*` global listeners | `Contract` |
| Async listener | `DomainEventPublisher` |
| Two instances of one class | `DomainEventPublisher` publishes to the topic it was constructed with, one instance for proposals and one for contracts; YAML tells them apart with `bean:`, which a class name can't |
| Metrics | `MicrometerTransitionListener`, attached to `onAnyTransitionComplete`, `onAnyTransitionError` and `onAnyTransitionRejected` of `Contract` |
| Execution id | `withExecutionIdFactory(...)` on `Contract` returns the host's request id, so the audit records, the trace and the tail's log lines join on it |
| `withExecutionLogging(...)` | every machine; `includeContext` off |

### 5.7 Definition Sourcing and Hot-Swap

The hourly contract's review window and auto-release gate live in its YAML root. A scenario loads it, runs a period under generation 1, rewrites the file, calls `replaceDefinition`, and runs the next period under generation 2, with a transition in flight across the swap finishing on the old topology.

- **The source is a composite**: `CompositeDefinitionSource.of(...)` over a `FileSystemDefinitionSource`, whose directory holds the root alone, and then a `ClasspathDefinitionSource`, where the root's imports are found. The file system comes first, so it shadows the shipped root — a trust decision, and `PATTERNS.md` says so.
- **What YAML can't name is applied at every load.** The first build and each reload go through one method, which loads the document and applies the host's executor and execution id factory. A reload without them would replace the shared executor with a default pool and the request ids with random ones.

The other machines load through `ClasspathDefinitionSource`.

## 6. Feature → Showcase Index

Status: **settled** — shape fixed by `requirements.md` and Phases 5b and 5c; **provisional** — Phase 6, see §7.

| 1.0 feature | Primary showcase | Contrast | Status |
| --- | --- | --- | --- |
| Lambda resolver / applier | `Proposal` | `Offer` | settled |
| Class resolver / applier | `Offer` | `Proposal` | settled |
| SpEL resolver / applier (YAML-only) | `proposal.transflux.yml` | the Java twin's lambdas | settled |
| Step, registered and inline | `escrow` components; `approve` body | — | settled |
| Operation, registered, reused by id | `fund-escrow` on `Offer.fund` and `Milestone.fund` | — | settled |
| Nested in-place operation | `approve` body | — | settled |
| Choice, `withNoMatchBehavior`, default branch | the two dispute resolutions | `Milestone.submitted` routing | settled |
| Loop (`repeatWhile`, `withMaxIterations`) | `settle-period` | `capture-funds` | settled |
| Retry as a loop | `capture-funds` (§5.1) | `InsufficientFundsException`, which is not retried | settled |
| Iteration limit (`TransfluxIterationLimitException`), and a route on it | `capture-funds` running out of attempts | `settle-period`, where it is only a guard | settled |
| Condition: reference | `is-fully-funded` across `Offer`, `Contract`, `Milestone` | — | settled |
| Condition: instance (Java) / `class:` (YAML) | `has-valid-terms` | — | settled |
| Condition: predicate, both arities | `is-overdue`, `Proposal` pre-conditions | — | settled |
| Condition: expression, named by its text | `Proposal.submit` | — | settled |
| Pre- / post-conditions | `Offer.extend`, `Offer.fund` | `Milestone.release` | settled |
| LIFO compensation, container's additive compensation | `fund-escrow` | `Milestone.release` | settled |
| Compensation channels: def, routes, `getCompensation`; a compensation reading the failure | §5.1 | — | settled |
| Compensation failures on the result (`compensationFailures()`) | a refund throwing while `Milestone.fund` rolls back | — | settled |
| Context mapping, all shapes | §5.4 | — | settled |
| Direct invocation (`execute`, `transitionTo`) | the dispute resolutions through `execute`; `Offer.extend` through `transitionTo` | `Proposal`'s triggers | settled |
| Manual trigger | `Proposal` | — | settled |
| Shared trigger | `Contract.cancel` | `Proposal.withdraw` | settled |
| Transition leaving several states | `Proposal.withdraw` | `Offer.fund`, `Milestone.refund` | settled |
| Queries (`canFire`, `canTransitionTo`, `canExecute`, `availableTransitions`) | `ProposalService`; `canExecute` in `ContractService` | — | settled |
| Event trigger with filter; `ProcessResult` | `Offer.escrow-settled` | `Contract.milestone-settled` | settled |
| Data trigger, host-driven tick | hourly `auto-release` | §5.1's alternative | settled |
| A trigger building its transition's context | `escrow-settled` (`input:`), `auto-release` (`mapper:`) | `milestone-settled`, which needs none | settled |
| Listeners, all three categories, global, async | §5.6 | — | settled |
| Rejection hook (`onRejected`, `onAnyTransitionRejected`) | `Contract` lifecycle audit, the metrics listener | — | settled |
| Execution id, `withExecutionIdFactory` | `Contract` (§5.6) | the other machines' random ids | settled |
| Async tail, `ForkableContext` | §5.5 | — | settled |
| Executor: `withAsyncPool` / `config.async`, `withAsyncExecutor` | fixed-price; hourly (§5.5) | — | settled |
| Reentrancy guard; the ban on driving the machine from its async work | `Contract` negative specs | the cascade of §5.2 | settled |
| Exception hierarchy (`TransfluxConditionException`, `TransfluxNoMatchException`, `TransfluxIterationLimitException`, `TransfluxContextException`) | `OfferService`, `ContractService` error handling | — | settled |
| `TransitionResult` paths and timings | every spec | — | settled |
| YAML DSL, libraries, imports, parity | all machines | — | settled |
| `DefinitionSource`, `CompositeDefinitionSource`, `replaceDefinition` | §5.7 | the machines loaded from the classpath | settled |
| Shipped execution logging | every machine | — | settled |
| Java component libraries, `include(...)` | §5.3 | the YAML libraries | settled |
| `ComponentFactory` behind YAML `class:` | `support/SampleComponentFactory`, for components with constructor dependencies | the no-arg components | settled |
| `bean:` in YAML | the two `DomainEventPublisher` instances | `class:` everywhere else | settled |
| `@name` bean references in SpEL | one condition in each module's YAML | — | settled |
| Metrics from a listener | `MicrometerTransitionListener`, compiled and specified in the plain module | — | settled |
| Spring starter | the Spring module | the plain module's `Main` | provisional |

## 7. Provisional Surface

The row is a Phase 6 item. The sample's assumption is written down so that the difference is visible when the real shape lands; the isolation column is what keeps the rewrite small.

| Feature | The sample assumes | Isolated in | Revisit when |
| --- | --- | --- | --- |
| Spring starter | Two beans, per `requirements.md` §4.10.2: a `ComponentFactory` backed by the context, and a `YamlDefinitionLoader` preconfigured with it, a bean resolver and a classpath source. Machines are the host's `@Bean` methods; libraries are beans attached with `include(...)` | the Spring module only; the plain module has no Spring dependency | Phase 6.1 |

If a Phase 6 item is cut or reshaped beyond these assumptions, §6 loses or changes the row; the sample does not keep a feature alive.

## 8. `PATTERNS.md`

One section per decision point, each with: the situation, the forms available, which to pick, cross-references into the source, and the anti-pattern. In-code comments at each canonical decision point are one to three lines of *why this form here* and point to the section rather than repeat it.

- Resolver and applier: lambda, class, YAML expression.
- Condition forms; registered vs. inline.
- Step, operation or choice; registered vs. declared in place; loops, and retry as a loop.
- A transition has one target: outcome-dependent states are separate transitions (§5.1, §4.3's disputes).
- Compensation: the three channels, route ordering, what the routed failure is, what LIFO does and does not span, reading `compensationFailures()`.
- Failure as a state: host-fired follow-up vs. outcome-on-entity with data triggers; the state the failed transition left.
- Contexts: transition context, `Void`, `Object`; when to map; write-back.
- Manual, event and data triggers; who supplies the context; shared triggers vs. a transition leaving several states; a trigger vs. `execute`; asking before firing; reading `ProcessResult`.
- State, transition and action listeners; observe-don't-gate, and why a listener does not change the entity; rejections; global listeners; async listeners.
- The async tail: what belongs in it, what a full pool does, context precedence; a pool or a host executor; an async action listener for the rest.
- Cross-machine coordination: action, host service, and why not a listener; a cascade that fails halfway is resumed, not undone.
- Sharing components: YAML libraries, a Java library attached with `include(...)`.
- Java or YAML; hot-swapping a definition: source order, and what a reload has to apply again.
- Wiring: plain Java with a `ComponentFactory`, `class:` or `bean:`, Spring *(provisional)*.
- Observability: execution logging, the execution id, framework loggers, metrics from the module's Micrometer listener.

## 9. Module Structure

Both modules join the multi-module build.

| Path | Contents |
| --- | --- |
| `transflux-examples-contracting/PATTERNS.md`, `README.md` | the cookbook; how to run |
| `.../contracting/domain/` | entities, `Money`, `Party`, `ContractType`, status enums |
| `.../contracting/components/` | actions, compensations, conditions, mappers, listeners, grouped by concern (`escrow`, `disputes`, `notifications`), each with its `*Components.register(def)` |
| `.../contracting/machines/` | Java DSL definitions, one class per machine |
| `.../contracting/service/` | host services: fire, read the result, coordinate across machines |
| `.../contracting/support/` | in-memory stores, fake escrow and notification services, `SampleComponentFactory`, `MicrometerTransitionListener` |
| `.../contracting/Main.java` | runnable scenarios |
| `src/main/resources/machines/` | `proposal`, `offer`, `contract-fixed-price`, `contract-hourly`, `contract-milestone` and `milestone`, each `.transflux.yml` |
| `src/main/resources/components/` | YAML libraries: `escrow`, `disputes` and `notifications`, each `.transflux.yml` |
| `src/test/groovy/` | Spock specs per machine, parity specs, scenario specs |
| `transflux-examples-contracting-spring/` | *provisional* — Spring Boot app depending on the plain module for domain and components; REST endpoints fronting `fire`, `processEvent`, `processDataChange` |

GroupId `org.transflux`; package root `org.transflux.examples.contracting`; `maven.deploy.skip` on both. The plain module depends on the core, `transflux-yaml` and `micrometer-core`, and declares nothing Spring of its own.

## 10. Maintenance Contract

- Both modules build and test in CI on every change. A core change that breaks them is a breaking change to the public API, whatever the core's own specs say.
- Versions track the core. Nothing is published.
- `PATTERNS.md` is reviewed with any core API change touching a documented decision point; the reviewer-checklist item goes into `CONTRIBUTING.md` with Phase 6.5.
- §6 is kept current; it is a 1.0 quality gate (Phase 6 §6.9).

## 11. Open Questions

None.
