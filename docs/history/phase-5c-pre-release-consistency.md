> Part of the [Transflux roadmap](../../todo.md). Shipped as v0.5.x; kept verbatim as the record of what landed. Combined design and work list: sections 2-6 are the design, section 8 is the work.

## Phase 5c: Pre-Release Consistency (v0.5.x, before Phase 6)

## 1. Summary

**Problem.** Phase 5b landed as 40+ incremental commits, and a review of the result found what such a series leaves behind: a handful of DSL positions which follow a different rule than their neighbours, code which lost its reason when the scopes and the body dispatch went, listeners which can't see a rejected transition or a failed compensation (so "metrics from listeners" does not hold), and prose in `requirements.md` and the JavaDoc which still describes the model before 5b. One finding is a design gap rather than a leftover: the host has to assemble a context before `processEvent` or `processDataChange` knows whether anything fires.

**Decision.** One more phase between 5b and 6. Its largest part is the trigger context (section 2): whoever selects the transition supplies its context, so an event or data trigger declares a mapping and the host passes none. Section 3 settles the naming rules and the smaller DSL decisions, section 4 gives the listeners what a metrics module needs, section 5 holds the runtime changes, section 6 the removals. Nothing here adds a feature a host asked for; every item either removes a special case or closes a hole the sample and Phase 6 would have to document.

**Rollout.** No switch, as in 5b: the public API is unstable before 1.0 and nothing is published. Each work item is one commit (or a short series) directly on `main`, with `requirements.md`, CLAUDE.md, the README, the JSON Schema, the corpus and `JavaDslSurface` corrected in the same commit. Phase 6 and the contracting sample start once the work items of section 8 are done.

## 2. Triggers assemble the context

Today `processEvent(eventId, eventData, context)` and `processDataChange(context)` take the firing context up front. The host builds it before any filter or gate has run - for a tick over many entities, once per entity - and when two transitions leaving one state differ in their context type, the type the host happened to build silently selects the transition, since a trigger whose transition rejects the context is passed over.

The rule which replaces it: **whoever selects the transition supplies its context.**

| Entry point | Who selects the transition | Who supplies the context |
| --- | --- | --- |
| `transitionTo`, `execute`, `fire` | The host | The host, as an argument |
| `processEvent` | The framework: the first trigger whose filter passes | That trigger's mapping, from the entity and the event |
| `processDataChange` | The framework: the first trigger whose gate holds | That trigger's mapping, from the entity |

```java
.transition("create-contract", "funded", "contract-created", SettlementContext.class, t -> t
    .eventTrigger("escrow-settled", e -> e
        .withEventId("ESCROW_SETTLED")
        .filter((offer, event) -> ((EscrowSettled) event).offerId().equals(offer.getId()))
        .mapping((offer, event) -> new SettlementContext(((EscrowSettled) event).settlementId())))
    .step("create-contract", new CreateContract()))

.transition("release-period", "period-in-review", "active", ReleaseContext.class, t -> t
    .manualTrigger("approve-period")                                    // the host fires it, and passes a ReleaseContext
    .dataTrigger("auto-release", d -> d
        .condition("review-window-elapsed")
        .mapping((contract, none) -> ReleaseContext.automatic(contract.currentPeriod())))
    .run("settle-period"))
```

```yaml
triggers:
  - id: escrow-settled
    type: event
    event: ESCROW_SETTLED
    filter: { spel: "#event.offerId == id" }
    input: { settlementId: "#event.settlementId" }
```

- **The mapping** is a `ContextMapper<? super T, Object, ? extends C>` given to `mapping(...)` on `EventTriggerDef` and `DataTriggerDef`: a lambda, or a class shared between triggers. Its caller's context is the event payload for an event trigger and `null` for a data trigger, which is what `mapTo` already receives from a caller with none. `mapFrom` is never called: there is nothing to write back into.
- **In YAML** a trigger of type `event` or `data` carries `input:` or `mapper:`, the keys a `run:` entry has, with `#event` bound beside the entity for an event trigger. `output:` is refused, as on a transition's async actions.
- **It runs once the filter or the gate has passed**, on the calling thread, and its result is checked as a call-site mapping's is: `null` or a wrong type for a transition which declared a context is a `TransfluxContextException` carrying the trigger's id, thrown from the entry point with nothing started. The scan does not move on to the next trigger.
- **The build requires it.** An event or data trigger on a transition whose context is neither `Object` nor `Void` declares a mapping; on `Void` a mapping is refused; on `Object` it is optional, and without one the transition runs with `null`. A registered trigger declares the mapping at its registration, against the context it registered with. Since the trigger now produces that context instead of consuming it, the check against every attaching transition is reversed for an event or data trigger: where the transition declares a context, the registration's must be it or a subtype. A manual trigger keeps today's check.
- **A filter sees the entity and the event, a gate the entity**, in every form. The Java filter becomes `BiPredicate<? super T, Object>` - entity first, as everywhere else - with `Predicate<Object>` over the payload kept; `#context` is unbound in both. A data trigger's gate is a condition against no context: reference, `Expression`, `Condition<? super T, Object>` and `Predicate<? super T>`, the `BiPredicate` form going since its second argument would always be `null`; a referenced condition must be registered against `Object`.
- **The entry points lose the context**: `processEvent(eventId, eventData)` and `processDataChange()` are the only forms. A host with per-call data the mapping needs puts it into the payload, which is its own object.

What goes: `processEvent(String, Object, Object)` and `processDataChange(Object)`; the rule "context compatibility is part of eligibility" with the skip it caused; the context argument of the internal `EventFilter`; `#context` in the filter and gate rows of `requirements.md` §3.9.

What it costs: it reverses 5b's G6. Data which is neither on the entity nor in the event comes from a service the mapping calls - a mapper class with its collaborators injected, `@name` in a YAML value - or rides in the payload.

| Alternative | Verdict | Reason |
| --- | --- | --- |
| The host, eagerly (today) | Rejected | The cost is paid before anything matched, and the context's type acts as a routing key |
| The host, lazily: `processEvent(id, data, transition -> context)` | Rejected | Host code switches on transition ids, YAML can't express it, and a wrong type is found only when the event arrives |
| A host context kept as the fallback beside a mapping | Rejected | Two sources need a precedence rule, and the eager cost stays for every trigger which did not declare a mapping |
| `context(...)` as the verb | Rejected | `context:` already names a class in YAML, on a registered trigger included |
| A `Function<T, C>` form for a data trigger | Not offered | One mapping type, one pair of YAML keys; additive if the unused lambda argument turns out to annoy |
| A payload-typed mapping, `ContextMapper<T, EscrowSettled, C>` | Rejected | The payload's type is not known at build, so it would be a wildcard the build can't check - the hole item 14 closes for steps. The mapping casts, as the filter does |
| The scan moving on when a mapping fails | Rejected | The trigger was selected; a broken mapping is a failure to report, not a reason to fire something else |

## 3. DSL consistency

### 3.1 Naming rules (N1-N3)

Three rules, which go into CLAUDE.md's conventions. Each is the rule most of the surface already follows, so the renames are the outliers and nothing else.

**N1. Setters.** `with` configures the def: a value, a flag, an executor, the state accessors, the rollback (`withId`, `withAsync`, `withAsyncPool`, `withStateResolver`, `withCompensation`). A bare verb declares a part of the flow: a member, a body, a condition, a trigger, a listener attachment, a route (`step`, `using`, `preCondition`, `filter`, `repeatWhile`, `onStart`, `forException`, `mapping`). YAML keys carry no `with` and do not change.

**N2. Getters.** A value - a record, a result, a payload, `Expression`, `DefinitionResource` - has record-style accessors. A view, a def and an exception use `get*`.

**N3. Absence.** A method whose absence is a normal outcome the caller branches on returns `Optional`. A record component stays nullable and documented.

| Today | After | Rule |
| --- | --- | --- |
| `maxIterations(3)` | `withMaxIterations(3)` | N1 |
| `onNoMatch(ERROR)` | `withNoMatchBehavior(ERROR)` | N1; it read as a listener hook beside `onStart` / `onError` |
| `onEvent("PAID")` | `withEventId("PAID")` | N1; the same |
| `StateMachine.generation()` | `getGeneration()` | N2 |
| `DefinitionLoadException.line()`, `.column()`, `.identifier()`, `.location()`, `.importChain()`, `.declarationPath()`, `.problem()` | `getLine()`, ... | N2 |
| `ProcessResult.firedTriggerId()` returning `null` | `Optional<String>` | N3; it is absent exactly when `result()` is |

| Alternative | Verdict | Reason |
| --- | --- | --- |
| No `with` anywhere | Rejected | About 500 call sites against 75 |
| Everything record-style, or everything `get*` | Rejected | About 230 and 340 call sites against 100; the second also means hand-written getters on records, which 5b §4.4 rejected |
| `Optional` on record components | Rejected | A record with `Optional` fields; the nullable components are pinned by the compact constructors already |

### 3.2 Other decisions

| # | Decision | Notes |
| --- | --- | --- |
| T1 | The shorthand `TransitionDef.eventTrigger(id, eventId)` is removed; `StateMachineDef` gains the bare `manualTrigger(id)`. | Two strings which swap silently: the swapped trigger compiles, builds and matches no event. An event trigger is always written with its configurer. The bare manual form is what a shared `cancel` trigger needs, where today it takes `t -> { }`. |
| V1 | Every host executable is `? super C`, as a `Step` and a `Compensation` already are. | Conditions and both predicate forms at every condition position, transition and action listeners at their hooks, `using(...)` and the typed registrations. A condition or an audit listener written against an interface the context implements, or against `Object`, is passed in place as it is. The def still declares the context it runs against, which is what the build checks read. Globals keep `Object`. YAML's type check widens with it: a class may declare the owner's context or a supertype at every position. |
| V2 | The untyped `step(id, step)`, `condition(id, condition)` and `condition(id, biPredicate)` registrations take `Object` for the context, not a wildcard. | A `Step<Offer, FundingContext>` registered untyped builds today, is run from any transition, and fails with a bare `ClassCastException`. It registers through the typed form, as a listener already has to. A lambda infers as before. YAML follows: a step or condition class registered without `context:` declares `Object`, and a refusal says to name its context. |
| Q1 | `canExecute(transitionId[, ctx])` on `EntityBinding`. | `fire` and `transitionTo` have a query and `execute` has none. `false` when the transition does not leave the current state, the context does not fit or a pre-condition rejects; an unknown id throws. |
| G1 | The getters leave the public def interfaces. | `getId()`, `getContextType()`, `getSourceStateIds()`, `getTargetStateId()` on `ActionDef`, `StateDef`, `TransitionDef`, the three trigger defs and `ListenerDef`. A def is reachable only inside its own configurer, and `StateMachineDef` offers no way to its transitions or actions, so they are a third of a read model. Reading a definition is the self-description theme (`todo.md`), designed as a whole. They stay on the impl classes. |

| Alternative | Verdict | Reason |
| --- | --- | --- |
| A carrier for the event id, `eventTrigger("paid", event("PAID"))` | Rejected | A type for one position |
| `Transition` passed to `Compensation` | Rejected | A fourth argument on every compensation; the execution id (4.3) is on the result, and the compensated action's context is already what it receives |
| Keep the def getters for validating a definition read from outside | Rejected | Nothing navigates to a def from outside its configurer, so they can't serve it |

## 4. Observability

The premise of 5b's P1 is that the listeners are enough for a metrics module. Three things are missing for it to hold.

### 4.1 A rejection hook (O1)

- `TransitionDef.onRejected(id, ...)` and `StateMachineDef.onAnyTransitionRejected(id, ...)`, in the three forms every hook has; YAML `onRejected:` in a transition's `listeners:` and `onAnyTransitionRejected:` among the global hooks.
- `TransitionPhase.REJECTED`. The payload carries the failed `TransitionResult`: its error is a `TransfluxConditionException` naming the condition which rejected or threw, what it threw being the cause - a pre-condition which throws notifies the hook too, where today it notifies nothing. The id rides on the error because the shipped trace runs at INFO while the framework's own condition line is DEBUG, off in production.
- It stands alone: a rejected transition never reached `onStart`, so the pairing of `onStart` with exactly one of `onComplete` / `onError` holds as it does today. Every execution which returns a result now notifies one of the two shapes.
- The shipped transition logging listener gains the phase, so a host which attached `withExecutionLogging(...)` sees a rejection in the trace.

### 4.2 Compensation failures on the result (O2)

A compensation which throws during a drain is logged at WARN and nothing else: its action is on `compensatedPath`, and the host reads it as rolled back. `TransitionResult` gains `compensationFailures()`, a list of `CompensationFailure(ActionPath path, Throwable error)` in drain order, empty when every compensation returned. `compensatedPath` keeps its meaning - the compensations which were invoked. The drain of an async action has no result to report to and stays a WARN. A transition's drain keeps its WARN too: a failed rollback leaves side effects in place, worth a line for a host that reads neither the result nor a listener.

### 4.3 Execution id (O3)

- `Transition.getExecutionId()` and `TransitionResult.executionId()`. Every listener payload carries the `Transition`, so no payload record changes.
- One id per execution, taken before the pre-conditions run; a transition's async actions carry its id. A view which belongs to no execution - what a `canFire` probe or a data trigger's gate receives - reports `null`.
- `StateMachineDef.withExecutionIdFactory(Supplier<String>)`, optional, called on the calling thread - so a host returns its own request or trace id from there. The default is `UUID.randomUUID()`: a `ThreadLocalRandom` draw holds 64 bits of state for 122 bits of UUID, and the secure generator's cost is negligible beside a transition's. A factory which throws, or returns `null` or blank, fails the call before anything runs. No YAML key, as for `withAsyncExecutor`. The factory is the definition's, as the class loader and the bean resolver are: a replacement which declares none draws random ids.
- The shipped trace (`withExecutionLogging`) appends `executionId=` to every line. The framework's own lines do not carry it: a listener can observe the id, so it is not the framework's to log.

| Alternative | Verdict | Reason |
| --- | --- | --- |
| A rejection delivered to `onError` without a start | Rejected | It breaks the pairing every listener relies on |
| A notification for a dispatch which fired nothing | Not offered | No transition exists to attach it to, and the host holds the `ProcessResult` |
| Pool metrics from the framework | Not offered | A host which wants them supplies the executor and binds it itself |
| `compensatedPath` reduced to the compensations which succeeded | Rejected | It changes the meaning of an existing field, and "invoked" is what a drain order is |
| A counter per handle for the id | Rejected | Not unique across restarts, which is what a log correlation needs |

## 5. Runtime

### 5.1 The executor follows the definition (R1)

A replacement definition's executor settings are logged as ignored today, so a hot-swapped `config.async` changes nothing. After: a replacement which declares an executor or a pool installs it with the snapshot. A pool the framework built for the earlier definition gets `shutdown()` without waiting - its queued work finishes, and a submission which still reaches it is refused and runs on the submitting thread, the path a full queue already takes. A host's executor is never shut down by the framework. A replacement which declares no async work keeps the executor in force; one with async work naming neither an executor nor a size runs on the default pool, as at build - a host applies its executor or factory to a loaded YAML definition to keep it - and a default-sized pool in force stays; one sizing a pool equal to the one in force - same sizes, a thread factory `equals` the one in force - keeps it. `close()` keeps its timeout, and waits within it for the pools a swap shut down as well as the one in force. `requirements.md` §2.7.6 is rewritten.

### 5.2 A bound tree which can be walked (R2)

Internal only. The aim is that a snapshot can be described without its defs, so the self-description theme is a walk and a public model, with no rework underneath.

1. `CompositeOperationExecutor` and `ChoiceBranchExecutor` leave `OperationDefImpl` and `ChoiceDefImpl` and become top-level package-private classes.
2. `Executable` is sealed over the three - step, operation, choice - and each exposes its children: an operation its members, a choice its branches, default branch and no-match behaviour.
3. `OperationDefImpl.boundMembers(...)` goes; `TransitionEngine` reads the members off the executable.
4. A bound member records whether it is a reference or a declaration in place, which is the one fact binding loses today.

Not in scope: defs retained by the snapshot, a visitor, any public type.

### 5.3 A component by bean name (R3)

`ComponentFactory` resolves by class, so a document can't name one of two beans of a class. YAML gains `bean:` wherever `class:` sits, the two excluding each other. It resolves through the bean resolver the loader already has for `@name` in expressions; without a resolver the key is a load error at its line. The instance is checked against its position as one named by `class:` is. `ComponentFactory` does not change.

## 6. Removals and renames

| # | What | Notes |
| --- | --- | --- |
| X1 | The component validation pass. | `Component.validate()`, `validateComponents`, its build phase line and `StateMachineDefImplComponentValidationSpec`. No rule in it can fail: a component is built from its bound record's own id. |
| X2 | `Registry` / `RegistryImpl` / `Component` become a map of registered actions on `BuildContext`. | One implementation, built once; `Component.Condition` is read by one negative `instanceof`, conditions being resolved through `BuildContext.conditions()` already. The `Registry` parameter travelling beside the `BuildContext` through about ten signatures goes with it. |
| X3 | `LiveExecution.contextOverrideStack` and `NULL_CONTEXT`. | The stack lets `runAction` re-read a context every executor is handed as an argument. It was the seam for dispatch from a Java body. The context is passed. |
| X4 | `StateMachineDefImpl.ConditionRegistration`. | It repeats `ConditionDescriptor` and `ConditionResolver`; a registration stores a descriptor. |
| X5 | The small leftovers of appendix A. | Dead members, branches unreachable by construction, test factories in main, lint. |
| X7 | A transition's listener hooks keyed by phase. | `TransitionDefImpl` and `GlobalListenerHooks` hold one list per transition hook, and `DefinitionValidator`, `StateMachineDefImpl.visitListenerDefs` and `StateMachineSnapshot` name each, so adding `REJECTED` meant five hand edits and a missed one drops listeners from validation or pool detection silently. A map keyed by `TransitionPhase`, iterated as `ActionDefImpl.getListeners(ActionPhase)` is. |
| X8 | A transition-side listener sink. | The `onStart` / `onComplete` / `onError` / `onRejected` overload families on `TransitionDefImpl`, and the `onAnyTransition*` ones on `StateMachineDefImpl`, repeat the same guard, validation and declaration per hook. One sink backs them, as `ActionListenerSink` backs every action-listener family. |
| X9 | Every listener hook behind a sink keyed by phase. | After X7 and X8 the nine `onAny*` hooks work two ways: the transition ones through `TransitionListenerSink`, the state and action ones through `attachGlobal` with `declareStateListener` / `declareActionListener`, and `DefinitionValidator` and `StateMachineSnapshot` still name each state and action hook. `ActionListenerSink` takes a null owner, as `TransitionListenerSink` does, and backs `onAnyAction*`; a `StateListenerSink` backs `StateDefImpl.onEntry` / `onExit` and `onAnyState*`. `GlobalListenerHooks` holds three sinks, `attachGlobal` and the two declare helpers go, and every pass iterates `StatePhase`, `TransitionPhase` and `ActionPhase`. |
| X10 | One listener sink base. | After X9 the three sinks repeat one body - an `EnumMap` per phase, the guard skipped without an owner, the owner label, `ListenerEntry.attach`, an unmodifiable `forPhase` - and differ in the phase enum, the listener def, the id label and the hook names. A sealed abstract base over the phase enum and the def holds the body; each subclass supplies the in-place def, the hook name switch and its instance form, and no caller changes. X8 rejected a generic sink with factory lambdas over two sinks; abstract methods need no lambdas, and over three sinks the guard, label and attach rules are worth one source. |
| X6 | Vocabulary in `core.impl` and the spec names. | Last, through IDEA's rename. "composite": `CompositeMember` -> `BoundMember`, `smCompositeOperations` -> `declarativeRegistrations`, `detectCompositeCycles` -> `detectRegistrationCycles`. "executor" for what a bound action runs, which reads as the async pool: `CompositeOperationExecutor` -> `OperationExecutable` and `ChoiceBranchExecutor` -> `ChoiceExecutable`, beside `StepExecutable`; `BuildContext.putExecutor` / `executorOf` -> `putExecutable` / `executableOf`. "inline": `ActionRef.Inline*` -> `InPlace*`, `collectInlineMemberContexts` -> `collectInPlaceMemberContexts`, the two build messages saying "declared inline". "scope": `scopeContext` -> `enclosingContext`. "operation" and "step" where any action is meant: `operationStack` -> `nestingStack`, `localStepId` -> `actionId`, `steps=` in `TransitionResult.toString()`. Specs: appendix B. |

## 7. Edits owed to documents

| Document | Edit | When |
| --- | --- | --- |
| `requirements.md` | Lines 97, 308: a compensation receives the failure. 441: no default source. 652, 1479: wrong section references. 815: "All four are optional" over two keys (and its corpus copy). 1552: six kinds. 1783: an inline condition's id. §2.3: the tree nests transitions under states. §2.7.2: the swap is a lock, the entity-type check comes first. 981: `transitionTo` is on the binding. "either authoring form" (5 places): three. | Item 1 |
| `requirements.md` | Each decision rewrites its own sections: §2.2.8, §3.3.3, §3.3.4, §3.9, §4.9.2 (section 2); §2.1.4, §2.2.10, §2.2.11, §4.10.3 (section 4); §2.7.6 (R1); §3.1.5 (R3) | With each work item |
| `README.md` | `Expression` in the package list; the `execution.action` and `yaml.binding` logger rows | Item 1 |
| `CLAUDE.md` | The level table takes the README's async lines; the status paragraph marks forked members as removed; N1-N3 under conventions | Items 1, 10 |
| `todo.md` | The 1.0 contract summary: no `Context` type, the condition forms as they are, "choices" for "multi-branch conditional operations"; hot-swap, definition sources, the queries, several source states and execution logging added. The Jackson 3 theme: no main source imports Jackson | Item 1 |
| Public JavaDoc | `StateMachine`: "four metadata accessors". `TransitionDef`, `StateMachineDef`: listener "metadata", `ActivateAction`. `State`: "associated metadata". `YamlDefinitionLoader`: `subscription.yml` | Item 1 |
| `docs/design/action-model-unification.md`, `action-sequence-grammar.md` | The banners name what Phase 5b and 5c superseded: `fork`, the single action slot, `Action` as the interface, the three positions | Item 1 |
| `docs/project-baseline.md`, `ide-plugin-roadmap.md` | SnakeYAML's version, the dangling Jackson reference; "operation classes" and "trigger classes" | Item 1 |
| `docs/roadmap/phase-6-integration-release.md` | §6.6: the Central Publisher Portal in place of OSSRH. §6.4: Logback and the SpEL pin are done. §6.7: "simple vs. composite operations". New items: an API-diff gate (japicmp or revapi) under §6.5, `Automatic-Module-Name` on both jars under §6.6. The phase starts after 5c | Item 2 |
| `docs/design/contracting-sample.md`, `docs/roadmap/contracting-sample.md` | Section 2 here: the event and data triggers declare mappings, the services pass no context to `processEvent`. §5.1: retry is the loop of 5b §2.6, with a row in §6. §5.4: `notify-parties` split into an `Object`-typed component and a mapped one. `fund` and `retry-funding`: one transition leaving two states, or the reason they are two. §5.2: the `refund` transition §4.4 lacks, and what compensates a cascade which fails halfway. §5.3: the offer root imports the escrow library. §5.1: the route which repeats the fallback. §4.2: the exit listener which mutates the entity. §4.3: completion per variant. §6: rows for direct invocation, `canExecute`, the rejection hook, compensation failures, the iteration limit, the executor, `CompositeDefinitionSource`, `bean:`; the Micrometer listener compiled in the module. Names: `*.transflux.yml`, `withAsync()`, `mapTo` / `mapFrom` | Item 22 |

## 8. Work items

Size: S - under a day, M - one to three days, L - more.

### 8.1 Documents and removals - any order

| # | Item | Size | Depends on | Status |
| --- | --- | --- | --- | --- |
| 1 | Prose which describes no pending change, per section 7; the root pom to `0.5.0-SNAPSHOT` | M | - | done |
| 2 | The Phase 6 document, per section 7 | S | - | done |
| 3 | X1: the component validation pass removed | S | - | done |
| 4 | X3: the context override stack removed, the context passed to `runAction` | M | - | done |
| 5 | X2: the registry becomes a map on `BuildContext` | M | 3 | done |
| 6 | X4: a condition registration stores a `ConditionDescriptor` | S | - | done |
| 7 | X5: appendix A | M | 3-6 | done |
| 8 | R2 (5.2): the executors top-level, `Executable` sealed, the reference flag on a bound member | M | 4, 5 | done |

### 8.2 The DSL - in this order

| # | Item | Size | Depends on | Status |
| --- | --- | --- | --- | --- |
| 9 | G1: the getters leave the def interfaces; `ActionDefSpec` and `ListenerDefSpec` follow | S | 7 | done |
| 10 | N1-N3 (3.1): the six renames, and the rules into CLAUDE.md | M | - | done |
| 11 | T1: `eventTrigger(id, eventId)` removed, bare `manualTrigger(id)` on `StateMachineDef` | S | 10 | done |
| 12 | Section 2: triggers assemble the context. Three commits: the event side with the filter's new shape, the data side with the gate against no context, then YAML (`input:` / `mapper:` on a trigger, schema, corpus) | L | 10, 11 | done |
| 13 | V1: `? super C` on conditions, predicates and listeners; the bound records and YAML's type check widen | M | 12 | done |
| 14 | V2: the untyped `step` and `condition` registrations take `Object` | S | 13 | done |
| 15 | Q1: `canExecute` | S | - | done |

### 8.3 Observability and runtime

16-18 all change how a `TransitionResult` is built, so they go in this order.

| # | Item | Size | Depends on | Status |
| --- | --- | --- | --- | --- |
| 16 | O3 (4.3): the execution id and its factory | M | - | done |
| 17 | O2 (4.2): compensation failures on the result | S | 16 | done |
| 18 | O1 (4.1): the rejection hook in both DSLs, the logging listener's new phase | M | 16 | done |
| 19 | R1 (5.1): the executor follows the definition | M | - | done |
| 20 | R3 (5.3): `bean:` in YAML | M | - | done |

### 8.4 Last

| # | Item | Size | Depends on | Status |
| --- | --- | --- | --- | --- |
| 23 | X7 (6): a transition's listener hooks keyed by phase | S | 18 | done |
| 24 | X8 (6): a transition-side listener sink | S | 23 | done |
| 25 | X9 (6): every listener hook behind a sink keyed by phase | M | 24 | done |
| 26 | X10 (6): one listener sink base | S | 25 | done |
| 21 | X6: the vocabulary renames and the spec renames of appendix B | M | everything above | done |
| 22 | The sample's design and roadmap documents, per section 7 | M | 12, 18, 20 | done |

## 9. Open questions

None.

## Appendix A. Small leftovers (item 7)

One commit or a few. A row is struck by deleting it; every row is struck.

Kept, and why: `CompensationSink` has one owner but keeps `ActionDefImpl` readable. `StateMachineDefImpl.getTransition`, `TransitionDefImpl.getActionDef` and `OperationDefImpl.getMembers` are test seams several specs read. The "has no executable" and "unsupported condition descriptor" throws stay: a pattern `switch` over the sealed type is not available on Java 17.

## Appendix B. Spec names (item 21)

| Spec | What it tests now | Action |
| --- | --- | --- |
| `StateMachineImplAsyncRejectionSpec` | Pool admission, an executor throwing something other than a rejection | Merge into `StateMachineImplAsyncExecutorSpec` |
| `OperationDefImplNestedPassThroughSpec` | Qualified paths of nested and repeated operations | Rename after the paths; "composite" leaves its titles |
| `OperationDefImplNestedMappingSpec` | Two features whose titles repeat `OperationDefImplMemberMappingSpec`'s | Compare the bodies; merge if they repeat |
| `StateMachineDefImplNestedIdUniquenessSpec` | In-place ids under one parent | Merge into `SiblingIdsSpec` |
| `StateMachineDefImplNestedCycleDetectionSpec` | Cycles among registrations | `DefinitionValidatorCycleSpec` |
| `StateMachineImplEntityBindingSpec`, `TransitionImplVoidContextSpec` | `EntityBindingImpl` | `EntityBindingImpl*Spec` |
| `ConditionContextHookSpec` | No production class: two features test a lambda, the third repeats `SpelConditionEvaluatorSpec` | Delete |
| `StateDefImplSpec`, `StateDefImplLambdaConfigurerSpec` | Two features each, overlapping | One spec |

`DefinitionValidator`, `TransitionEngine`, `ListenerNotifier` and `BuildContext` get no spec of their own: their behaviour is pinned through the `StateMachineImpl*` and `StateMachineDefImpl*` specs, and a spec per class would repeat them.
