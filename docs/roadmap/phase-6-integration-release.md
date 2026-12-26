> Part of the [Transflux roadmap](../../todo.md). Forward-looking; not yet started. [Phase 5c](../history/phase-5c-pre-release-consistency.md), which it waited for, has shipped.

## Phase 6: Integration, Polish & Release Prep (v0.6.0 → v1.0.0)
*Target: 1.0-grade integration, infrastructure, and documentation.*

### Carried Findings
*Standing item. A defect or gap found by a review of earlier work, too small to re-open that phase for and not worth carrying as a comment in the source. Each is closed, or explicitly deferred past 1.0, before §6.9's sign-off.*

- [ ] **The catch seams stop one class short of `Throwable`.** `TransitionEngine.execute`, `LiveExecution.runAction`, `AsyncActionsTask`, `TransitionEngine.submitAsyncActions`, `CompensationDrain` and the three notify seams catch `Exception` and `Error` separately. A throwable that is neither — what `@SneakyThrows` or any generic sneaky rethrow can raise — escapes both, so nothing drains, no `ERROR` listener fires, and the caller receives a raw throwable in place of a `TransitionResult`. Catching `Throwable` closes it, and precise rethrow still infers `RuntimeException | Error`, so no signature changes. Note that the `Error` rule itself is not in question: a `VirtualMachineError` says the VM is broken, and the framework unwinds rather than second-guessing which of them a rollback handler might survive.

### 6.1 Spring Starter (Optional)
- [ ] Target **Spring Boot 3.4.x** (Spring Framework 6.2.x). **Documented Java floor: Java 17+ across the board** — the core library targets Java 17, and the optional Spring integration also requires Java 17 (Spring 6 mandates it). Document the Java 17 floor in the README and in the Spring-integration section of the user guide.
- [ ] `transflux-spring` module: an auto-configuration providing two beans — a `ComponentFactory` backed by the application context (`context::getBean` for a bean, `AutowireCapableBeanFactory::createBean` for a class which is not one), and a `YamlDefinitionLoader` preconfigured with that factory, a bean resolver over the context and a `ClasspathDefinitionSource`.
- [ ] Documented wiring for the Java DSL, which needs no support: a `@Bean StateMachine<T>` method passing the host's beans to the DSL, a library bean attached with `include(...)`, and Spring closing the machine at shutdown.

There is no `@EnableTransflux`, no properties-bound configuration and no bean discovery (`requirements.md` §4.10.2); bean autodiscovery is a post-1.0 theme in `todo.md`.

### 6.2 Component Factory
- [x] `ComponentFactory` in core: a class in, an instance out, `reflective()` by default, and the YAML loader's only instantiation path (`requirements.md` §6.2). Nothing is left here: the Spring-backed factory is §6.1's.

### 6.3 Observability
- [x] ~~Consistent SLF4J logging with predictable logger names.~~ **Moved to §4.7.** The policy lives in CLAUDE.md §Logging.
- [ ] Re-check §4.7's logger names and level discipline against the shipped release, since Phase 5's YAML code lands between the two.

There is no metrics SPI: counters and timings come from the transition and action listeners (`requirements.md` §4.10.3), and a Micrometer listener module is the first 1.x addition.

### 6.4 1.0 Dependency Baseline Refresh

Phase 1.1 captured the dependency versions present in the repo when bootstrapping. Before 1.0, bump to the target 1.0 baseline:

- [x] **Jackson** 2.18.0 → **2.22.x**, every module aligned through `jackson-bom` - done in §5.12, when the schema validator brought `jackson-databind` in and core dropped the `jackson-core` it never used (staying on the 2.x line; Jackson 3 migration is queued as a Post-1.0 / 2.x theme).
- [ ] **Spock** 2.3-groovy-4.0 → **2.4-groovy-4.0**.
- [ ] **Groovy** 4.0.28 → latest 4.0.x.
- [ ] **SLF4J** 2.0.17 → latest 2.0.x.
- [x] **Logback** (test scope) 1.5.18 → latest 1.5.x - at 1.5.32.
- [ ] Maven plugin versions audited and aligned with current Maven 3.9.x recommendations.
- [x] Pin the exact SpEL 6.2.x patch version - pinned at 6.2.13; re-check it with the other bumps.
- [ ] Update `pom.xml` and re-run the full Spock specification suite after each bump to catch behavioral regressions.

### 6.5 CI/CD and Quality Infrastructure
- [ ] Basic GitHub Actions workflow (build + test).
- [ ] Code-quality gates: SpotBugs, Checkstyle, PMD.
- [ ] Security vulnerability scanning.
- [ ] API-diff gate (japicmp or revapi) against the last release, active from 1.0: a binary- or source-incompatible change to the public packages fails a 1.x build.
- [ ] Code-coverage reporting (JaCoCo + Codecov).
- [ ] Required status checks for PRs; branch protection on `main`.
- [ ] Dependabot for dependency updates.
- [ ] Issue / PR / bug-report templates.
- [ ] `CONTRIBUTING.md`.
- [ ] Pre-commit hook configuration.

### 6.6 Maven Central Publishing
- [ ] Complete POM metadata (name, description, URL, licenses, developers, SCM).
- [ ] Publishing configuration for the Central Publisher Portal (`central-publishing-maven-plugin`).
- [ ] Source jar and Javadoc jar plugins.
- [ ] GPG signing configuration.
- [ ] Central Publisher Portal account and `org.transflux` namespace verification. OSSRH is retired; the Portal is the only path to Maven Central.
- [ ] `Automatic-Module-Name` in the manifest of both jars (`org.transflux.core`, `org.transflux.yaml`), so a modular host can require them before the library ships a `module-info`.
- [ ] Release automation (version bumping, tagging, changelog, deployment).
- [ ] GitHub releases with artifacts.

### 6.7 Documentation
- [ ] Complete README (badges, install snippets, hello-world example).
- [ ] Getting-started guide.
- [ ] Architecture overview (mirrors `requirements.md` §2 but reader-oriented).
- [ ] Configuration reference.
- [ ] Best-practices / patterns guide (when to use a step, an operation or a choice, in place vs. registered, manual vs. event vs. data triggers, etc.).
- [ ] Migration guide template for breaking changes (will be reused at 2.0).
- [ ] Complete API Javadoc.
- [ ] Example application: the contracting sample, plain-Java and Spring Boot modules — tracked in [contracting-sample.md](contracting-sample.md), which runs interleaved with this phase.

### 6.8 Release Engineering
- [ ] Register the YAML schema with SchemaStore as a self-hosted catalog entry: `fileMatch` `*.transflux.yml`, `url` the Pages address the schema's `$id` names. Hosting it in SchemaStore's repository instead would mean draft-07 and open objects, which the loader contradicts.
- [ ] Semantic versioning policy document.
- [ ] Backward-compatibility policy.
- [ ] Release notes template.
- [ ] Community infrastructure: GitHub Discussions, SECURITY.md, code of conduct.

### 6.9 1.0 Quality Gates
- [ ] Spock specification coverage ≥ 80% for core packages.
- [ ] No critical or high-severity security findings.
- [ ] Performance baseline established (basic benchmarks; not a 1.0 feature, but a baseline to detect regressions).
- [ ] API surface review and sign-off; the contracting sample's findings list and this phase's carried findings are empty or explicitly deferred.
- [ ] Both contracting sample modules build, all their specs pass, and every item in the 1.0 contract summary is exercised by the sample — the reverse index in [the design](../design/contracting-sample.md) §6 is current.
- [ ] Load test of representative workflow.
- [ ] Documentation completeness verification.

