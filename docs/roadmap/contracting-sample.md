> Part of the [Transflux roadmap](../../todo.md). Forward-looking; not yet started. Design: [docs/design/contracting-sample.md](../design/contracting-sample.md).

## Contracting Sample Application (alongside Phase 6, v0.6.0 → v1.0.0)
*Target: every item of the 1.0 contract demonstrated in one domain, in both DSLs, and both DSLs fine-tuned against a real caller before the API sign-off.*

**Shape of the track.** It starts once Phase 5c has shipped and interleaves with Phase 6: S1–S6 need nothing from Phase 6 and can run before or between its items; S7 waits for Phase 6.1 and is the first out-of-repo-style caller of what it ships. Each item is sized to one working session. A machine item delivers the Java definition, its YAML twin, the parity spec and the `PATTERNS.md` sections it is the primary showcase for — the two DSLs are written side by side, since comparing them is half the point.

| Item | Output | Depends on |
| --- | --- | --- |
| S1 Scaffold, domain, fakes | module, entities, stores, fake services, component factory | Phase 5c |
| S2 `Proposal` | notifications library, machine ×2 DSLs, specs | S1 |
| S3 Escrow components and `Offer` | shared components, machine ×2, specs | S2; Phase 5 §5.4 (entity-type contravariance) |
| S4 `Milestone` | machine ×2, specs | S3 |
| S5 `Contract`: shared set and fixed-price | disputes library, machine ×2, specs | S3 |
| S6 `Contract`: hourly and milestone-based; cross-machine; hot-swap | two machines ×2, scenario specs | S4, S5 |
| S7 Spring sibling | module, REST surface, integration specs | S6; Phase 6.1 |
| S8 Close | `PATTERNS.md` and README complete, reverse index verified | all |

**Provisional items.** S7 is written against the assumption in the design's §7. When Phase 6.1 lands differently, the item here is re-cut rather than the Phase 6 item bent to fit.

### Findings
*Standing item. A DSL friction point found while writing the sample is recorded here with the item that found it, then fixed in the core (and in `requirements.md`, `JavaDslSurface`, the YAML corpus) — not worked around in the sample. The list must be empty or explicitly deferred before Phase 6 §6.9's API sign-off.*

- [x] Registrations were invariant in the entity type, so a component shared across entity types had to be a generic class. Decided: accept `? super T`; scheduled as Phase 5 §5.4. (Found by the design, before S1.)

### S1 Scaffold, Domain, Fakes
- [ ] `transflux-examples-contracting` module in the multi-module build; depends on the core and `transflux-yaml`; `maven.deploy.skip`; Spock + Groovy test deps; Surefire's `**/*Spec` include inherited.
- [ ] Builds in the GitHub Actions workflow, creating it if Phase 6 §6.5 has not; a failing sample fails the build.
- [ ] `domain/`: `Proposal`, `Offer`, `Contract`, `Milestone`, `Money`, `Party`, `ContractType`, status enums.
- [ ] `support/`: `InMemoryStore<T>`; `FakeEscrowService`, scriptable per call to throw `InsufficientFundsException` and `EscrowProviderException` (outcome known / unknown, carrying the provider's reference), so a retry can fail twice and then succeed; `FakeNotificationService`; a domain-event sink specs can read; `SampleComponentFactory`, through which YAML `class:` references get their collaborators by constructor; a map of named beans for the loader's bean resolver.
- [ ] Skeleton `README.md` and `PATTERNS.md` with the section list from the design's §8.

### S2 `Proposal`
- [ ] `components/notifications/` with `NotificationComponents.register(def)` and `components/notifications.transflux.yml`: the `Object`-typed `record-activity`.
- [ ] `machines/ProposalMachine` and `machines/proposal.transflux.yml` per design §4.1 — YAML uses the `spel:` resolver and applier.
- [ ] `withdraw` as one transition leaving `draft` and `submitted`; `Void` context, `record-activity` receiving `null`; predicate and id-less expression pre-conditions; async state entry listener, a `DomainEventPublisher` YAML names by `bean:`; `withExecutionLogging` with an entity label.
- [ ] `ProposalService`: ask `canFire` / `availableTransitions`, fire, read `TransitionResult`.
- [ ] Specs: happy path; pre-condition rejection notifies `onRejected` alone; wrong-state fire; non-null context against `Void`; parity.
- [ ] `PATTERNS.md`: resolver and applier; condition forms; manual triggers, a transition leaving several states, asking before firing.

### S3 Escrow Components and `Offer`
- [ ] `components/escrow/` with `EscrowComponents.register(def)` and `components/escrow.transflux.yml`: `reserve-escrow`, `capture-funds`, `record-ledger-entry`, `release-escrow`, `refund-escrow`, the `fund-escrow` operation, `is-fully-funded`, `no-pending-reconciliation`, `capture-pending`, `capture-funds`' `onError` audit listener. `notify-parties` joins the notifications library.
- [ ] Retry and compensation per design §5.1: `capture-funds` as a loop with an idempotent refund; on `reserve-escrow` a fallback and two routes, the provider-error one branching on `isOutcomeUnknown()` and reading the provider's reference off the failure; `getCompensation` on `record-ledger-entry`.
- [ ] `machines/OfferMachine` and `offer.transflux.yml` per design §4.2: class resolver and applier; `fund` leaving `accepted` and `funding-failed`, reaching `fund-escrow` through the `EscrowFromFunding` mapper class with write-back; pre- and post-condition; `escrow-settled` event trigger with a filter and a mapping; `notify-parties` in the tail; the observing exit listener on `extended`; one listener declared in place at each of `fund`'s four hooks under one id; the registered `audit-trail` on `fund` and `create-contract`.
- [ ] `OfferService`: `extend` through `transitionTo`; the host-fired `mark-funding-failed` follow-up, only from `accepted`; `processEvent` with the payload alone; `Contract` creation and initial-state placement.
- [ ] Specs: insufficient funds → release → `funding-failed` → `fund` again, and a second failure from `funding-failed` leaving the offer there; a capture succeeding on its third attempt; attempts running out → the release queued; unknown-outcome provider error → reconciliation route, and `fund` rejected until reconciled; a reservation that itself fails, flagged when its outcome is unknown and leaving nothing to release or reconcile when it is known; post-condition rejection drains after a successful capture; routes see the failure that ended the transition; the mapping's write-back; the context the event trigger builds; an event whose filter passes nothing; parity.
- [ ] `PATTERNS.md`: compensation; retry as a loop; failure as a state (with the data-trigger alternative as a contrast snippet); one target per transition; contexts and mapping.

### S4 `Milestone`
- [ ] `machines/MilestoneMachine` and `milestone.transflux.yml` per design §4.4, reusing `fund-escrow` through a second mapping, behind `no-pending-reconciliation`; `refund` leaving `funded`, `submitted` and `revision-requested`.
- [ ] Revision cycle; dispute path on the shared dispute conditions (stubbed here if S5 has not landed, moved into the library there).
- [ ] Specs: revision re-entry; `fund` rejected after an unknown outcome until reconciled; LIFO within `fund` and within `release`, and that a failed `submit` unwinds nothing of `fund`; a refund compensation that throws mid-drain, reported on `compensationFailures()` while the rest still runs; `refund` from each of its states, and not from `defined` or `approved`; the action listener on `capture-funds` firing from this machine too; parity.

### S5 `Contract`: Shared Set and Fixed-Price
- [ ] `components/disputes/` with its `register(def)` method, attached with `include(...)`, and `components/disputes.transflux.yml`, which imports the escrow library; `ContractMachines.define(ContractType)` with the common states and transitions.
- [ ] Fixed-price variant and `contract-fixed-price.transflux.yml`: submission / revision / approval; disputes from `submitted`; the two dispute-resolution choices (`withNoMatchBehavior(ERROR)` without a default; a default branch), run through `canExecute` and `execute` in `ContractService`; `approve` body with a nested in-place operation and a step written against a wider context; the shared `cancel` trigger.
- [ ] Listeners per design §5.6: transition audit at all four hooks, branching on `firedBy`; the registered `audit-trail` attached through `onAny*`; `MicrometerTransitionListener`, its version managed in the root pom and `docs/project-baseline.md`; `withExecutionIdFactory` returning the request id.
- [ ] The tail per design §5.5: a mapped and a forked member on `approve`, a mapped and a shared-context member on `resolve-for-provider`, the `ResolutionNotice` mapper class shared by the two resolutions; the pool sized by `config.async`.
- [ ] Specs: dispute branches and `TransfluxNoMatchException`; the audit's rejection record, and none for a query; the metrics listener's three outcomes against a `SimpleMeterRegistry`; one execution id across the audit, the result and the tail; a tail member failing while the next still runs; a full pool running the tail on the caller's thread; reentrancy and the ban on driving the machine from the tail; parity.
- [ ] `PATTERNS.md`: step / operation / choice; listeners; the async tail; sharing components.

### S6 `Contract`: Hourly and Milestone-Based; Cross-Machine; Hot-Swap
- [ ] Hourly variant and `contract-hourly.transflux.yml`: `period-in-review`, disputes leaving it; `approve-period` and the `auto-release` data trigger on one transition, the latter building the `ReleaseContext` through a mapper class; `close`, refused while an approved entry is unreleased; `settle-period` as a loop over the period's approved entries, `maxIterations` guarding against a cursor that never advances.
- [ ] Milestone-based variant and `contract-milestone.transflux.yml`: `milestone-settled` event trigger filtered on all milestones settled.
- [ ] `MilestoneService` → `ContractService` hand-off; the resumable cancellation refund cascade per design §5.2; the listener-based anti-pattern as a commented contrast.
- [ ] Hot-swap scenario per design §5.7 through a `CompositeDefinitionSource`, file system first; one method loading the document and applying the host's executor and execution id factory, used by the build and by every reload.
- [ ] `Main.java` scenarios: fixed-price happy path from proposal to release; funding failure and retry; dispute resolution; hourly tick with nothing eligible, then auto-release; milestone-based completion; hot-swap.
- [ ] Specs: tick matching nothing (`ProcessResult.fired()` false); a loop's iterations drained in LIFO order after a failure, and the guard failing a runaway loop; auto-release blocked then allowed; contract completes only when every milestone is settled; a cascade failing halfway leaves the contract `active` and a second `cancel` finishes it; `cancel` rejected with a milestone that is `disputed`, `approved` or awaiting reconciliation; generations across the swap, the host's executor still in force after it; parity ×2.
- [ ] `PATTERNS.md`: event and data triggers; loops; cross-machine coordination; Java or YAML; hot-swap.

### S7 Spring Sibling *(provisional)*
- [ ] `transflux-examples-contracting-spring`: Spring Boot app on the plain module's domain and components, through the `transflux-spring` starter's two beans; components as beans; machines as `@Bean` methods, Java and YAML one each; a library bean attached with `include(...)`.
- [ ] REST: manual triggers (`POST /proposals/{id}/submit`), events (`POST /webhooks/escrow`), data tick (`POST /admin/tick`).
- [ ] One `@name` SpEL condition through the starter's bean resolver; configuration properties for the fake escrow's behaviour.
- [ ] Integration specs over the REST surface; module `README.md` with the endpoint catalog.
- [ ] `PATTERNS.md`: Spring wiring.

### S8 Close
- [ ] `PATTERNS.md`: every section populated, each citing a sample location, each with its anti-pattern; provisional markers removed or the section cut with its feature; the observability section cites the module's Micrometer listener, as the proof that the listeners are enough for metrics.
- [ ] Module `README.md`: build and run; a tour following the design's reverse index.
- [ ] Reverse index (design §6) verified row by row against the 1.0 contract summary in `todo.md`.
- [ ] Findings list empty or explicitly deferred.
- [ ] Core `README.md` references the sample as the learning resource.
- [ ] `CONTRIBUTING.md` reviewer-checklist item (with Phase 6.5).
