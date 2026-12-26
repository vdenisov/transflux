# Transflux

Transflux is a lightweight microflow orchestration library designed to automate and coordinate state changes for business entities. It focuses on orchestrating transitions (including step sequencing, pre- / post-conditions, triggers, error handling, and compensations), unlike long‑running workflow engines like Camunda or Flowable.

## Goals
- Lightweight, embeddable library that integrates easily with existing codebases
- No dedicated persistence: operates on your existing domain entities and persistence frameworks
- Reliable orchestration of complex transitions with compensations (Saga‑like)
- Reusable components: actions, conditions, triggers, listeners
- Both programmatic and declarative (via YAML DSL) definitions

See requirements.md for the full vision and scope.

## Project Status
Phases 1 through 5c are complete: the programmatic builder, paired `StateResolver` / `StateApplier`, `TransitionResult` with executed/compensated action paths and timing metadata, actions with conditions and compensations, manual / event / data triggers, and state, transition and action listeners are all in place. Phase 4 added the compensation engine with exception-specific routing (`forException(...)`), fire-and-forget async work, each unit with its own rollback (since Phase 5b a transition's `asyncActions(...)`), async listeners on the same executor, the framework's logging baseline together with the shipped `ExecutionLogging` listeners. Phase 4b interrupted it and shipped first: every position that holds an ordered list of actions — a declarative container, a choice's branch, its default branch, and a transition's body — now admits one member grammar, so a member may carry a call-site mapper and be declared in place as a step, an operation or a choice. Phase 5 added the YAML DSL: a definition written in YAML, split into documents that import each other and read through a `DefinitionSource` the host chooses, loads to the same `StateMachineDef` the Java builder produces, and a running state machine can be handed a new definition with `replaceDefinition(...)`. Phase 5b simplified the surface before release: a step is a leaf and orchestration is declarative, an action is declared in place or registered once and reached through `run(...)`, a call site maps the caller's context to the callee's with two lambdas or YAML `input:` / `output:` blocks, async work is a transition's `asyncActions(...)`, any action may loop with `repeatWhile(...)`, and an expression is written `spel("...")`. Phase 5c made the surface consistent: an event or data trigger builds the context of the transition it fires, a transition rejected by a pre-condition notifies `onRejected`, a `TransitionResult` carries an execution id and the compensations which failed, a replaced definition brings its executor with it, and a YAML document can name a component by `bean:`. Spring integration and release preparation are Phase 6.

The project is in active design and the public API is unstable. **No releases are published before v1.0** — see `todo.md` for the phased roadmap.

## Build
- Prerequisites: JDK 17+ to build (enforced via Maven toolchains); the library compiles to Java 17 bytecode and is compatible with Java 17+ runtimes. Maven 3.9+.
- Run tests: `mvn -q clean test`
- Run a single spec: `mvn -q test -pl transflux-core -Dtest=StateMachineImplSpec`
- Coverage report, per module: `transflux-core/target/site/jacoco/index.html` and `transflux-yaml/target/site/jacoco/index.html`

## YAML Definitions
The YAML DSL lives in its own module, `org.transflux:transflux-yaml`, which depends on `transflux-core` (nothing is published before 1.0, so for now it is built from this repository). It adds SnakeYAML, and `spring-expression`, which the core module declares optional: a Java host needs it only for a definition which writes an expression, and one which does without it is refused where the expression is declared.

A loader reads a root document and everything it imports through a `DefinitionSource`, and returns a definition that is not built yet - the host can complete it in Java before `build()`:

```java
YamlDefinitionLoader loader = YamlDefinitionLoader.builder(new ClasspathDefinitionSource()).build();
StateMachine<Subscription> sm = loader.load("subscription.transflux.yml", Subscription.class).build();
```

The loader caches nothing, so reloading is loading again and replacing the definition. A document the loader refuses throws `DefinitionLoadException` (naming the file, line and declaration), and a definition that does not build throws from `replaceDefinition`; in both cases the running definition stays as it was:

```java
long generation = sm.replaceDefinition(loader.load("subscription.transflux.yml", Subscription.class));
```

`ClasspathDefinitionSource`, `FileSystemDefinitionSource` and `CompositeDefinitionSource` ship with the module; a database or a Git repository is a `DefinitionSource` the host writes itself (`requirements.md` §2.6).

**Editor support.** The format has a JSON Schema, published at `https://vdenisov.github.io/transflux/schema/transflux-v1.schema.json` and shipped in the jar as `org/transflux/yaml/transflux-v1.schema.json`. Name your documents `*.transflux.yml` and map that pattern to the schema in the editor, or put the schema on the document's first line:

```yaml
# yaml-language-server: $schema=https://vdenisov.github.io/transflux/schema/transflux-v1.schema.json
```

The schema is for autocomplete and early feedback only; the loader is the validator, and it also checks what a schema cannot see - classes, expressions, imports and duplicate ids.

## Package Structure
- `org.transflux.core` — entry point (`Transflux`), `StateMachine` / `StateMachineDef`, `ListenerDef` (the surface shared by the three listener defs), `ComponentFactory` (how a class a definition names becomes an instance), and the `Preconditions` argument-precondition helpers.
- `org.transflux.core.state` — `State`, `StateDef`, the host-supplied `StateResolver` / `StateApplier` bridges, and the entry/exit listener surface (`StateListener`, its `StateListenerDef` builder, and the `StateChange` / `StatePhase` payload).
- `org.transflux.core.transition` — `Transition` (the read-only runtime view, which a step's body, conditions and listeners all receive), `TransitionDef` and `AsyncActionsDef` (the members a transition runs once it has committed), `TransitionResult`, `ProcessResult` (the outcome of `processEvent` / `processDataChange`), `ActionPath` (the qualified-id value carrier in `TransitionResult.executedPath` / `compensatedPath`), `CompensationFailure` (a compensation that threw during a rollback, in `TransitionResult.compensationFailures`), and the start/complete/error/rejected listener surface (`TransitionListener`, its `TransitionListenerDef` builder, and the `TransitionExecution` / `TransitionPhase` payload).
- `org.transflux.core.action` — `Step` (the Java body of a step, the one action form a host implements) and `ActionKind`, `ActionSequence` (the member grammar every ordered action list shares — a container, a choice's branch, its default branch, a transition's body and its async actions), `Compensation`, `ContextMapper`, the def-side types (`ActionDef` and its `StepDef` / `OperationDef` forms, `ChoiceDef`, `BranchDef`, `DefaultBranchDef`, `NoMatchBehavior`, `ForkableContext`), and the start/complete/error listener surface (`ActionListener`, its `ActionListenerDef` builder, and the `ActionExecution` / `ActionPhase` payload).
- `org.transflux.core.condition` — `Condition`, and `Expression`, the text of an expression a condition or an event filter takes, written `spel("...")`.
- `org.transflux.core.exception` — `TransfluxException` and its subclasses.
- `org.transflux.core.trigger` — `Trigger` (the runtime view a transition listener's payload names as the origin) and its kinds `ManualTrigger` / `EventTrigger` / `DataTrigger`, with the def-side builders `ManualTriggerDef` / `EventTriggerDef` / `DataTriggerDef`. A trigger is declared on a transition, or registered once on the state machine and attached by id wherever it is wanted. Manual triggers fire via `entity(e).fire(...)`; event and data triggers fire via the host-driven `entity(e).processEvent(...)` / `processDataChange(...)`. `entity(e).canFire(...)`, `canTransitionTo(...)`, `canExecute(...)` and `availableTransitions(...)` ask whether a transition would start, executing nothing.
- `org.transflux.core.logging` — the shipped logging listeners: `ExecutionLogging` configures and creates them, and `StateMachineDef.withExecutionLogging(...)` attaches all three.
- `org.transflux.yaml` (module `transflux-yaml`) — the loader: `YamlDefinitionLoader` reads a YAML definition through a `DefinitionSource` into a `StateMachineDef`, and reports a document it refuses as a `DefinitionLoadException` naming the identifier, line, column and enclosing declarations.
- `org.transflux.yaml.source` (module `transflux-yaml`) — where definition documents come from: the `DefinitionSource` SPI and its `DefinitionResource`, plus `ClasspathDefinitionSource`, `FileSystemDefinitionSource` and `CompositeDefinitionSource`, which asks an ordered list of sources and takes the first that finds the document.
- `org.transflux.core.impl` — framework-internal implementations: every `*Impl` — including `StateMachineImpl`, the handle a host holds, and the `StateMachineSnapshot` it hands out per call, which is what `StateMachine.replaceDefinition(...)` swaps — `BuildContext`, what one build hands every definition it builds, the bound-record / action-ref infrastructure, the SpEL evaluation utilities (`ConditionResolver`, `SpelGate`, `SpelConditionEvaluator`), the runtime-internal `LiveExecution` and `TransitionImpl`, the `Loggers` holder declaring the logger tree, and the shared utilities (`ValidationUtils`, `ThrowingUtils`). User code should not depend on this package directly.

## Logging

Transflux logs through SLF4J and ships no binding or configuration of its own — the host owns both.

**Logger names are virtual packages, not class names.** Implementation types are concentrated in `org.transflux.core.impl` so they can see each other package-privately without widening the public surface, which makes the real package structure useless for configuration: you would be choosing between "all of Transflux" and one class whose name may change between releases. The names below instead describe concerns, so a host can silence `org.transflux.execution` wholesale or `org.transflux.execution.action` alone. A single class routinely spans several of them.

| Logger | Covers |
| --- | --- |
| `org.transflux.build.lifecycle` | build phase boundaries; one completion line per build |
| `org.transflux.build.validation` | ref / context / cycle checks, id claims, definition-time overwrites |
| `org.transflux.build.binding` | defs to bound records — what each id resolved to, and where each action declared in place was bound |
| `org.transflux.execution.transition` | transition lifecycle: start, applier, outcome |
| `org.transflux.execution.action` | per-action dispatch, nesting, call-site context mapping |
| `org.transflux.execution.condition` | pre-, post- and branch-condition evaluation |
| `org.transflux.execution.compensation` | compensation capture and drain |
| `org.transflux.execution.async` | executor lifecycle; a transition's async actions, their submission and outcome; async listeners never started |
| `org.transflux.execution.listener` | observer failures |
| `org.transflux.trigger` | dispatch scans, filters, gates |
| `org.transflux.yaml.source` | which definition source answered an identifier, and where a miss looked |
| `org.transflux.yaml.parse` | which documents were read, from where |
| `org.transflux.yaml.binding` | which definition call each document entry became; type arguments left to the runtime check |

**The execution trace is a separate subtree.** `org.transflux.trace.state`, `.transition` and `.action` carry only what the shipped logging listeners write, and only when a host attached them — `withExecutionLogging(...)` for all three globally, or `ExecutionLogging.atLevel(...).stateListener()` (and its siblings) on a single owner. Silencing `org.transflux.execution` leaves a trace you asked for untouched. Every line goes out at the level you chose, and carries ids and paths only - the execution's id among them, so one run's lines join on `executionId=`, which `StateMachineDef.withExecutionIdFactory(...)` lets you set to your own request or trace id: the entity appears as the label you supply with `withEntityLabel(...)`, the context only with `withContext()`, durations only with `withTimings()`, and a failure as its type, never its message. The attached listeners use nine ids - `transflux-log-state-entry`, `transflux-log-state-exit`, `transflux-log-transition-start`, `transflux-log-transition-complete`, `transflux-log-transition-error`, `transflux-log-transition-rejected`, `transflux-log-action-start`, `transflux-log-action-complete` and `transflux-log-action-error` (`ExecutionLogging.*_LISTENER_ID`) - each declared in place at its own hook, where no other listener may take it.

**Only leaves emit.** A name is either a grouping level or a logger, never both, so no line ever arrives from `org.transflux.build` or `org.transflux.execution` themselves — they exist purely so you can configure a subtree.

**Levels.**

| Level | What to expect | Volume |
| --- | --- | --- |
| ERROR | Nothing. Failures are returned on `TransitionResult` or thrown. | — |
| WARN | An observer threw and was swallowed; a compensation threw during a drain (logged although a transition's result and its error listeners carry it too: a failed rollback leaves side effects in place); an async action failed or was never started; a definition-time setter overwrote a previous value; an async action may share its context; a `WARN`-mode choice matched nothing. | rare |
| INFO | Build completion, executor lifecycle, and the start of a compensation drain. **Never per transition.** | per build / per rollback |
| DEBUG | Per transition: outcome, pre- and post-condition results, the trigger scan and why each candidate was skipped, applier invocation, the submission of its async actions. Per build: phase boundaries, and each bound component and what it resolved to. | O(transitions) |
| TRACE | Per action: entry and exit with the qualified path, and the call-site mapping decision. Per async action: its preparation, how it obtained its context, and its completion. Per branch or loop condition: the evaluated value. Per loop: how many iterations it ran. | O(actions) |

INFO staying off the per-transition path is the rule held hardest: a host running thousands of transitions a second did not ask for thousands of INFO lines, and the outcome is already on the returned `TransitionResult`.

**The framework never logs your entity or your context.** Ids, class names, states, and qualified paths only — at any level, including inside exception messages. The same rule covers a throwable's type rather than its message wherever the framework reports a failure of its own. A host that wants payloads in its logs does that through a listener, where the decision is the host's to make.

**Framework logging does not duplicate the listener SPI.** `ActionListener`, `TransitionListener` and `StateListener` already expose the execution trace, and a host that registers one controls its format, level, and cost. Framework logging covers what a listener cannot observe: trigger dispatch scans, condition evaluations, reference resolution, call-site mapping, compensation drains, and the build pipeline.

Both levels of `org.transflux.execution.condition` are worth knowing apart: DEBUG gives pre- and post-conditions, one line per transition, while a choice's branch selectors and a loop's condition sit at TRACE because they run once per branch, or once per iteration, of an action.

To see why a `processEvent(...)` fired nothing, raise `org.transflux.trigger` to DEBUG — the scan reports its candidate count and one line per candidate with the reason it was passed over.

## Contributing and Workflow
- Default branch: `main`.
- Commit messages: follow Conventional Commits (e.g., `feat: add state validation`, `fix: correct transition check`).

## License
Apache License 2.0. See LICENSE for details.
