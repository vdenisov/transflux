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

package org.transflux.core.impl

import org.transflux.core.StateMachine
import org.transflux.core.TestContext
import org.transflux.core.exception.TransfluxNoMatchException
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.action.BranchDef
import org.transflux.core.action.Compensation
import org.transflux.core.action.ContextMapper
import org.transflux.core.action.OperationDef
import org.transflux.core.action.ChoiceDef
import org.transflux.core.action.DefaultBranchDef
import org.transflux.core.action.NoMatchBehavior
import org.transflux.core.action.Step
import org.transflux.core.state.StateApplier
import org.transflux.core.state.StateResolver
import org.transflux.core.transition.ActionPath
import org.transflux.core.transition.Transition
import org.transflux.core.transition.TransitionDef
import spock.lang.Specification

import java.util.function.Consumer
import java.util.function.Predicate

import static org.transflux.core.condition.Expression.spel

class ChoiceDefImplIntegrationSpec extends Specification {

    static class ChildCtx {
        String tag
    }

    static class Entity {
        String state
        int priority
        String tier
        List<String> trail = []

        Entity(String state) {
            this.state = state
        }
    }

    /** Records which build's instance was created and which one actually ran. */
    static class Recorder implements Step<Entity, TestContext> {
        static final List<Recorder> RAN = []

        @Override
        void execute(Entity entity, TestContext context, Transition transition) {
            RAN << this
        }
    }

    static class TrailStep implements Step<Entity, TestContext> {
        final String tag

        TrailStep(String tag) {
            this.tag = tag
        }

        @Override
        void execute(Entity entity, TestContext context, Transition transition) {
            entity.trail << tag
        }
    }

    static class TrailWithCompStep implements Step<Entity, TestContext> {
        final String tag

        TrailWithCompStep(String tag) {
            this.tag = tag
        }

        @Override
        void execute(Entity entity, TestContext context, Transition transition) {
            entity.trail << tag
        }

        @Override
        Compensation<Entity, TestContext> getCompensation(Entity entity, TestContext context) {
            String captured = tag
            return { Entity e, TestContext c, f -> e.trail << ("-" + captured) } as Compensation<Entity, TestContext>
        }
    }

    static class ThrowingStep implements Step<Entity, TestContext> {
        @Override
        void execute(Entity entity, TestContext context, Transition transition) {
            throw new RuntimeException('boom')
        }
    }

    def 'three-branch choice: predicate branch matches'() {
        given:
        def applied = []
        def sm = build(applied,
            { smd -> smd.condition('critical-cond', { Entity e -> e.priority >= 10 } as Predicate) },
            { t -> t.operation('op', { OperationDef<Entity, TestContext> c ->
                c.choice('route', { ChoiceDef<Entity, TestContext> cs ->
                    cs.branch('critical', { BranchDef<Entity, TestContext> b ->
                        b.condition('critical-cond').step('esc', new TrailStep('escalate'))
                    })
                      .branch('high', { BranchDef<Entity, TestContext> b ->
                        b.condition(spel('priority >= 8')).step('hi', new TrailStep('hi-priority'))
                    })
                      .branch('vip', { BranchDef<Entity, TestContext> b ->
                        b.condition('vip-pred', { Entity e -> e.tier == 'VIP' } as Predicate)
                         .step('vip-step', new TrailStep('vip'))
                    })
                })
            }) })
        def entity = new Entity('s1')
        entity.priority = 12

        when:
        def result = sm.entity(entity).transitionTo('s2', new TestContext())

        then:
        result.success
        entity.trail == ['escalate']
        // Branch steps run through the central step runner and are recorded; the choice
        // executor itself is also dispatched through the runner, so its id appears last.
        result.executedPath*.toString() == ['op', 'op/route', 'op/route/esc']
        applied == ['s2']
    }

    def 'three-branch choice: expression branch matches'() {
        given:
        def applied = []
        def sm = build(applied,
            { smd -> smd.condition('critical-cond', { Entity e -> e.priority >= 10 } as Predicate) },
            { t -> t.operation('op', { OperationDef<Entity, TestContext> c ->
                c.choice('route', { ChoiceDef<Entity, TestContext> cs ->
                    cs.branch('critical', { BranchDef<Entity, TestContext> b ->
                        b.condition('critical-cond').step('esc', new TrailStep('escalate'))
                    })
                      .branch('high', { BranchDef<Entity, TestContext> b ->
                        b.condition(spel('priority >= 8')).step('hi', new TrailStep('hi-priority'))
                    })
                      .branch('vip', { BranchDef<Entity, TestContext> b ->
                        b.condition('vip-pred', { Entity e -> e.tier == 'VIP' } as Predicate)
                         .step('vip-step', new TrailStep('vip'))
                    })
                })
            }) })
        def entity = new Entity('s1')
        entity.priority = 9

        when:
        def result = sm.entity(entity).transitionTo('s2', new TestContext())

        then:
        result.success
        entity.trail == ['hi-priority']
        result.executedPath*.toString() == ['op', 'op/route', 'op/route/hi']
    }

    def 'three-branch choice: registered-condition-reference branch matches when earlier branches do not'() {
        given:
        def applied = []
        def sm = build(applied,
            { smd -> smd
                .condition('critical-cond', { Entity e -> e.priority >= 10 } as Predicate)
                .condition('vip-cond', { Entity e -> e.tier == 'VIP' } as Predicate) },
            { t -> t.operation('op', { OperationDef<Entity, TestContext> c ->
                c.choice('route', { ChoiceDef<Entity, TestContext> cs ->
                    cs.branch('critical', { BranchDef<Entity, TestContext> b ->
                        b.condition('critical-cond').step('esc', new TrailStep('escalate'))
                    })
                      .branch('high', { BranchDef<Entity, TestContext> b ->
                        b.condition(spel('priority >= 8')).step('hi', new TrailStep('hi-priority'))
                    })
                      .branch('vip', { BranchDef<Entity, TestContext> b ->
                        b.condition('vip-cond').step('vip-step', new TrailStep('vip'))
                    })
                })
            }) })
        def entity = new Entity('s1')
        entity.priority = 3
        entity.tier = 'VIP'

        when:
        def result = sm.entity(entity).transitionTo('s2', new TestContext())

        then:
        result.success
        entity.trail == ['vip']
        result.executedPath*.toString() == ['op', 'op/route', 'op/route/vip-step']
    }

    def 'first-match-wins: only the first matching branch runs'() {
        given:
        def applied = []
        def sm = build(applied, { smd -> }, { t -> t.operation('op', { OperationDef<Entity, TestContext> c ->
            c.choice('route', { ChoiceDef<Entity, TestContext> cs ->
                cs.branch('a', { BranchDef<Entity, TestContext> b ->
                    b.condition('a-cond', { Entity e -> true } as Predicate).step('a-step', new TrailStep('A'))
                })
                  .branch('b', { BranchDef<Entity, TestContext> b ->
                    b.condition('b-cond', { Entity e -> true } as Predicate).step('b-step', new TrailStep('B'))
                })
            })
        }) })
        def entity = new Entity('s1')

        when:
        def result = sm.entity(entity).transitionTo('s2', new TestContext())

        then:
        result.success
        entity.trail == ['A']
        result.executedPath*.toString() == ['op', 'op/route', 'op/route/a-step']
    }

    def 'default fallback runs when no branch matches'() {
        given:
        def applied = []
        def sm = build(applied, { smd -> }, { t -> t.operation('op', { OperationDef<Entity, TestContext> c ->
            c.choice('route', { ChoiceDef<Entity, TestContext> cs ->
                cs.branch('a', { BranchDef<Entity, TestContext> b ->
                    b.condition('a-cond', { Entity e -> false } as Predicate).step('a-step', new TrailStep('A'))
                })
                  .defaultBranch({ DefaultBranchDef<Entity, TestContext> d ->
                    d.step('default-step', new TrailStep('default'))
                })
            })
        }) })
        def entity = new Entity('s1')

        when:
        def result = sm.entity(entity).transitionTo('s2', new TestContext())

        then:
        result.success
        entity.trail == ['default']
        result.executedPath*.toString() == ['op', 'op/route', 'op/route/default-step']
    }

    def 'WARN with no match and no default: choice is skipped; preceding steps still recorded'() {
        given:
        def applied = []
        def sm = build(applied, { smd -> }, { t -> t.operation('op', { OperationDef<Entity, TestContext> c ->
            c.step('before', new TrailStep('before'))
             .choice('route', { ChoiceDef<Entity, TestContext> cs ->
                cs.branch('a', { BranchDef<Entity, TestContext> b ->
                    b.condition('a-cond', { Entity e -> false } as Predicate).step('a-step', new TrailStep('A'))
                })
                 .withNoMatchBehavior(NoMatchBehavior.WARN)
            })
        }) })
        def entity = new Entity('s1')
        def capture = LogCapture.start('org.transflux.execution.condition')

        when:
        def result = sm.entity(entity).transitionTo('s2', new TestContext())

        then:
        result.success
        entity.trail == ['before']
        result.executedPath*.toString() == ['op', 'op/before', 'op/route']
        applied == ['s2']

        and: 'the warning names the choice by its path, as the executed path does'
        capture.messages().contains('Choice matched no branch and has no default, actionPath=op/route')

        cleanup:
        capture?.stop()
    }

    def 'SILENT with no match and no default: choice skipped without logging, transition succeeds'() {
        given:
        def applied = []
        def sm = build(applied, { smd -> }, { t -> t.operation('op', { OperationDef<Entity, TestContext> c ->
            c.step('before', new TrailStep('before'))
             .choice('route', { ChoiceDef<Entity, TestContext> cs ->
                cs.branch('a', { BranchDef<Entity, TestContext> b ->
                    b.condition('a-cond', { Entity e -> false } as Predicate).step('a-step', new TrailStep('A'))
                })
                 .withNoMatchBehavior(NoMatchBehavior.SILENT)
            })
        }) })
        def entity = new Entity('s1')

        when:
        def result = sm.entity(entity).transitionTo('s2', new TestContext())

        then:
        result.success
        entity.trail == ['before']
        // Same shape as the WARN case — the choice itself was dispatched and returned
        // normally, so its id is on executedPath even though no branch ran.
        result.executedPath*.toString() == ['op', 'op/before', 'op/route']
        applied == ['s2']
    }

    def 'ERROR with no match and no default: transition fails and applier is skipped'() {
        given:
        def applied = []
        def sm = build(applied, { smd -> }, { t -> t.operation('op', { OperationDef<Entity, TestContext> c ->
            c.choice('route', { ChoiceDef<Entity, TestContext> cs ->
                cs.branch('a', { BranchDef<Entity, TestContext> b ->
                    b.condition('a-cond', { Entity e -> false } as Predicate).step('a-step', new TrailStep('A'))
                })
                 .withNoMatchBehavior(NoMatchBehavior.ERROR)
            })
        }) })
        def entity = new Entity('s1')

        when:
        def result = sm.entity(entity).transitionTo('s2', new TestContext())

        then:
        !result.success
        result.error instanceof TransfluxNoMatchException
        result.error.message == "Choice 'op/route' had no matching branch and no default"
        result.error.choicePath == ActionPath.of('op', 'route')
        result.error.choiceId == 'route'
        applied.isEmpty()
    }

    def 'executed step ids include taken branch steps in order and not other branches'() {
        given:
        def applied = []
        def sm = build(applied, { smd -> }, { t -> t.operation('op', { OperationDef<Entity, TestContext> c ->
            c.choice('route', { ChoiceDef<Entity, TestContext> cs ->
                cs.branch('taken', { BranchDef<Entity, TestContext> b ->
                    b.condition('taken-cond', { Entity e -> true } as Predicate)
                     .step('t1', new TrailStep('t1'))
                     .step('t2', new TrailStep('t2'))
                     .step('t3', new TrailStep('t3'))
                })
                  .branch('skipped', { BranchDef<Entity, TestContext> b ->
                    b.condition('skipped-cond', { Entity e -> true } as Predicate)
                     .step('s1', new TrailStep('s1'))
                })
            })
        }) })
        def entity = new Entity('s1')

        when:
        def result = sm.entity(entity).transitionTo('s2', new TestContext())

        then:
        result.success
        entity.trail == ['t1', 't2', 't3']
        result.executedPath*.toString() == ['op', 'op/route', 'op/route/t1', 'op/route/t2', 'op/route/t3']
    }

    def 'compensation inside a taken branch runs in LIFO when a subsequent step throws'() {
        given:
        def applied = []
        def sm = build(applied, { smd -> }, { t -> t.operation('op', { OperationDef<Entity, TestContext> c ->
            c.choice('route', { ChoiceDef<Entity, TestContext> cs ->
                cs.branch('only', { BranchDef<Entity, TestContext> b ->
                    b.condition('only-cond', { Entity e -> true } as Predicate)
                     .step('s1', new TrailWithCompStep('a'))
                     .step('s2', new TrailWithCompStep('b'))
                     .step('s3', new ThrowingStep())
                })
            })
        }) })
        def entity = new Entity('s1')

        when:
        def result = sm.entity(entity).transitionTo('s2', new TestContext())

        then:
        !result.success
        result.error.message == 'boom'
        result.executedPath*.toString() == ['op', 'op/route', 'op/route/s1', 'op/route/s2', 'op/route/s3']
        result.compensatedPath*.toString() == ['op/route/s2', 'op/route/s1']
        entity.trail == ['a', 'b', '-b', '-a']
        applied.isEmpty()
    }

    def 'branch referencing an unknown action id is rejected at build time'() {
        when:
        build([], { smd -> }, { t -> t.operation('op', { OperationDef<Entity, TestContext> c ->
            c.choice('route', { ChoiceDef<Entity, TestContext> cs ->
                cs.branch('critical', { BranchDef<Entity, TestContext> b ->
                    b.condition('critical-cond', { Entity e -> true } as Predicate)
                     .run('escalate-immediatly')
                })
            })
        }) })

        then: 'the typo fails the build rather than the first execution that takes this branch'
        def e = thrown(TransfluxValidationException)
        e.message.contains("choice 'route'")
        e.message.contains("branch 'critical'")
        e.message.contains("'escalate-immediatly'")
        e.message.contains('unknown action id')
    }

    def 'default branch referencing an unknown action id is rejected at build time'() {
        when:
        build([], { smd -> }, { t -> t.operation('op', { OperationDef<Entity, TestContext> c ->
            c.choice('route', { ChoiceDef<Entity, TestContext> cs ->
                cs.branch('a', { BranchDef<Entity, TestContext> b ->
                    b.condition('a-cond', { Entity e -> false } as Predicate).step('a-step', new TrailStep('A'))
                })
                 .defaultBranch({ DefaultBranchDef<Entity, TestContext> d -> d.run('no-such-step') })
            })
        }) })

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains("choice 'route'")
        e.message.contains('default branch')
        e.message.contains("'no-such-step'")
        e.message.contains('unknown action id')
    }

    def 'a branch cannot run what the enclosing operation declared in place'() {
        when: 'only a registration is referenced'
        build([], { smd -> }, { t -> t.operation('op', { OperationDef<Entity, TestContext> c ->
            c.step('shared', new TrailStep('shared'))
             .choice('route', { ChoiceDef<Entity, TestContext> cs ->
                cs.branch('only', { BranchDef<Entity, TestContext> b ->
                    b.condition('only-cond', { Entity e -> true } as Predicate).run('shared')
                })
            })
        }) })

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "transition 't' > operation 'op' > choice 'route' > branch 'only' " +
            "references unknown action id 'shared': a reference reaches registered actions only, and an action declared in place is referenced by nothing"
    }

    def 'a branch may reference a container declared after the one holding the choice'() {
        given: 'members bind after every container is built, not while each one builds'
        def applied = []
        def sm = build(applied,
            { smd -> smd.operation('first', TestContext, { OperationDef<Entity, TestContext> op ->
                    op.choice('route', { ChoiceDef<Entity, TestContext> cs ->
                        cs.branch('only', { BranchDef<Entity, TestContext> b ->
                            b.condition('always', { Entity e -> true } as Predicate).run('second')
                        })
                    })
                })
                .operation('second', TestContext, { OperationDef<Entity, TestContext> op ->
                    op.step('inner', new TrailStep('from-second'))
                })
            },
            { t -> t.run('first') })
        def entity = new Entity('s1')

        when:
        def result = sm.entity(entity).transitionTo('s2', new TestContext())

        then:
        result.success
        entity.trail == ['from-second']
        result.executedPath*.toString() == ['first', 'first/route', 'first/route/second', 'first/route/second/inner']
    }

    def 'a failing branch member is named by its whole enclosing position'() {
        when: 'the id is unknown, so resolution reports where it was declared'
        build([], { smd -> },
            { t -> t.operation('op', { OperationDef<Entity, TestContext> c ->
                c.choice('route', { ChoiceDef<Entity, TestContext> cs ->
                    cs.branch('critical', { BranchDef<Entity, TestContext> b ->
                        b.condition('critical-cond', { Entity e -> true } as Predicate)
                         .run('ghost')
                    })
                })
            }) })

        then: 'each level of the nesting appears, so the branch is locatable and not merely named'
        def e = thrown(TransfluxValidationException)
        e.message.startsWith("transition 't' > operation 'op' > choice 'route'"
                                 + " > branch 'critical' references unknown action id 'ghost'")
    }

    def 'branch referencing an id registered as a condition is rejected at build time'() {
        when:
        build([], { smd -> smd.condition('not-an-action', { Entity e -> true } as Predicate) },
            { t -> t.operation('op', { OperationDef<Entity, TestContext> c ->
                c.choice('route', { ChoiceDef<Entity, TestContext> cs ->
                    cs.branch('critical', { BranchDef<Entity, TestContext> b ->
                        b.condition('critical-cond', { Entity e -> true } as Predicate)
                         .run('not-an-action')
                    })
                })
            }) })

        then: 'the id resolves, but to the wrong kind of component'
        def e = thrown(TransfluxValidationException)
        e.message.contains("choice 'route'")
        e.message.contains("branch 'critical'")
        e.message.contains("'not-an-action'")
        e.message.contains('not an action')
    }

    def 'an inline mapper on a branch member is applied at the boundary'() {
        given:
        def applied = []
        def seen = []
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .withStateApplier({ e, s -> applied.add(s); e.state = s } as StateApplier<Entity>)
            .step('child-step', ChildCtx, { Entity e, ChildCtx c, Transition tr ->
                seen << c.tag
            } as Step)
            .state('s1')
            .transition('t', 's1', 's2', TestContext, { t ->
                t.operation('op', { OperationDef<Entity, TestContext> c ->
                    c.choice('route', { ChoiceDef<Entity, TestContext> cs ->
                        cs.branch('only', { BranchDef<Entity, TestContext> b ->
                            b.condition('always', { Entity e -> true } as Predicate)
                             .run('child-step',
                                  { entity, TestContext p -> new ChildCtx(tag: p.tag + '-inline') } as ContextMapper)
                        })
                    })
                })
            })
            .state('s2')

        when:
        def result = smd.build().entity(new Entity('s1')).transitionTo('s2', new TestContext('parent-tag'))

        then:
        result.success
        seen == ['parent-tag-inline']
    }

    def 'a choice nested inside a branch selects and reports at two levels'() {
        given:
        def applied = []
        def sm = build(applied, { smd -> },
            { t -> t.operation('op', { OperationDef<Entity, TestContext> c ->
                c.choice('outer', { ChoiceDef<Entity, TestContext> cs ->
                    cs.branch('high', { BranchDef<Entity, TestContext> b ->
                        b.condition(spel('priority >= 5'))
                         .choice('inner', { ChoiceDef<Entity, TestContext> ics ->
                             ics.branch('vip', { BranchDef<Entity, TestContext> ib ->
                                 ib.condition('is-vip', { Entity e -> e.tier == 'VIP' } as Predicate)
                                   .step('vip-leaf', new TrailStep('vip-leaf'))
                             }).defaultBranch({ DefaultBranchDef<Entity, TestContext> d ->
                                 d.step('plain-leaf', new TrailStep('plain-leaf'))
                             })
                         })
                    }).defaultBranch({ DefaultBranchDef<Entity, TestContext> d ->
                        d.step('low-leaf', new TrailStep('low-leaf'))
                    })
                })
            }) })
        def entity = new Entity('s1')
        entity.priority = 7
        entity.tier = 'VIP'

        when:
        def result = sm.entity(entity).transitionTo('s2', new TestContext())

        then: 'each choice pushed its own id, so the leaf reports at full depth'
        result.success
        entity.trail == ['vip-leaf']
        result.executedPath*.toString() == ['op', 'op/outer', 'op/outer/inner', 'op/outer/inner/vip-leaf']
    }

    def 'a nested choice falls through to its own default branch'() {
        given:
        def applied = []
        def sm = build(applied, { smd -> },
            { t -> t.operation('op', { OperationDef<Entity, TestContext> c ->
                c.choice('outer', { ChoiceDef<Entity, TestContext> cs ->
                    cs.branch('high', { BranchDef<Entity, TestContext> b ->
                        b.condition(spel('priority >= 5'))
                         .choice('inner', { ChoiceDef<Entity, TestContext> ics ->
                             ics.branch('vip', { BranchDef<Entity, TestContext> ib ->
                                 ib.condition('is-vip', { Entity e -> e.tier == 'VIP' } as Predicate)
                                   .step('vip-leaf', new TrailStep('vip-leaf'))
                             }).defaultBranch({ DefaultBranchDef<Entity, TestContext> d ->
                                 d.step('plain-leaf', new TrailStep('plain-leaf'))
                             })
                         })
                    })
                })
            }) })
        def entity = new Entity('s1')
        entity.priority = 7
        entity.tier = 'REGULAR'

        when:
        def result = sm.entity(entity).transitionTo('s2', new TestContext())

        then:
        result.success
        entity.trail == ['plain-leaf']
    }

    def 'branches share one parent, so an id declared in place may not repeat across them: #scenario'() {
        when: 'a branch adds no path segment, so both would report route/common'
        build([], { smd -> smd.step('common', new TrailStep('registered')) },
            { t -> t.operation('op', { OperationDef<Entity, TestContext> c ->
                c.choice('route', { ChoiceDef<Entity, TestContext> cs -> cs
                    .branch('never', { BranchDef<Entity, TestContext> b -> b
                        .condition('no', { Entity e -> false } as Predicate)
                        .step('common', new TrailStep('common')) })
                    .branch('taken', { BranchDef<Entity, TestContext> b -> second.call(b
                        .condition('yes', { Entity e -> true } as Predicate)) }) })
            }) })

        then:
        def e = thrown(TransfluxValidationException)
        e.message == expected

        where:
        scenario               | second                                          || expected
        'declared in both'     | { b -> b.step('common', new TrailStep('dup')) } || "Step id 'common' is already declared in place in transition 't' > operation 'op' > choice 'route'; an action declared in place is named by its path, so its id is unique among the actions under its parent - give one of them another id"
        'run beside the other' | { b -> b.run('common') }                        || "transition 't' > operation 'op' > choice 'route' runs 'common' by reference and declares an action 'common' in place; both would report the same path, so give the one declared in place another id"
    }

    def 'a step several branches run is registered once and run from each'() {
        given:
        def sm = build([], { smd -> smd.step('common', new TrailStep('common')) },
            { t -> t.operation('op', { OperationDef<Entity, TestContext> c ->
                c.choice('route', { ChoiceDef<Entity, TestContext> cs -> cs
                    .branch('never', { BranchDef<Entity, TestContext> b -> b
                        .condition('no', { Entity e -> false } as Predicate)
                        .run('common') })
                    .branch('taken', { BranchDef<Entity, TestContext> b -> b
                        .condition('yes', { Entity e -> true } as Predicate)
                        .run('common') }) })
            }) })
        def entity = new Entity('s1')

        when:
        def result = sm.entity(entity).transitionTo('s2', new TestContext())

        then:
        result.success
        entity.trail == ['common']
        result.executedPath*.toString() == ['op', 'op/route', 'op/route/common']
    }

    def "a sibling of the choice cannot reach what a branch declared"() {
        when: 'what a branch declares is referenced by nothing'
        build([], { smd -> },
            { t -> t.operation('op', { OperationDef<Entity, TestContext> c -> c
                .choice('route', { ChoiceDef<Entity, TestContext> cs ->
                    cs.branch('only', { BranchDef<Entity, TestContext> b -> b
                        .condition('yes', { Entity e -> true } as Predicate)
                        .step('buried', new TrailStep('buried')) }) })
                .run('buried') })
            })

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "transition 't' > operation 'op' references unknown action id 'buried': a reference reaches registered actions only, and an action declared in place is referenced by nothing"
    }

    def 'a machine keeps the choice members it was built with when the def is built again'() {
        given: 'a choice whose branch member is declared in place, so each build builds its own'
        Recorder.RAN.clear()
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .withStateApplier({ e, s -> e.state = s } as StateApplier<Entity>)
        smd.state('s1')
            .transition('t', 's1', 's2', TestContext, { t ->
                t.operation('op', { OperationDef<Entity, TestContext> c ->
                    c.choice('route', { ChoiceDef<Entity, TestContext> cs -> cs
                        .branch('other', { BranchDef<Entity, TestContext> b -> b
                            .condition('no', { Entity e -> false } as Predicate)
                            .step('other-leaf', new Recorder()) })
                        .branch('taken', { BranchDef<Entity, TestContext> b -> b
                            .condition('yes', { Entity e -> true } as Predicate)
                            .step('leaf', new Recorder()) }) })
                })
            })
        smd.state('s2')

        def first = smd.build()
        def second = smd.build()

        when: 'the first machine runs after a second was built from the same def'
        def result = first.entity(new Entity('s1')).transitionTo('s2', new TestContext())

        then: 'it dispatched the member from its own build, not from the later one'
        result.success
        Recorder.RAN.size() == 1

        and: "each build produced its own choice, and the leaf the first one ran is its own build's"
        def firstRoute = choiceOf(first)
        def secondRoute = choiceOf(second)
        !firstRoute.is(secondRoute)
        def firstLeaf = firstRoute.branches()[1].members()[0].action()
        def secondLeaf = secondRoute.branches()[1].members()[0].action()
        firstLeaf.id() == 'leaf'
        !firstLeaf.is(secondLeaf)
    }

    /**
     * Digs the choice's executor out of a built machine: the transition's body holds the
     * container as its only member, and the container holds the choice this spec declares.
     */
    private static choiceOf(machine) {
        def body = machine.snapshot().transitions['t'].boundAction.action()
        def container = body.members()[0].action().action()
        container.members()[0].action().action()
    }

    def 'a choice attaches straight to a transition, with no wrapping operation'() {
        given:
        def applied = []
        def sm = build(applied, { smd -> },
            { t -> t.choice('route', { ChoiceDef<Entity, TestContext> cs -> cs
                .branch('low', { BranchDef<Entity, TestContext> b -> b
                    .condition('is-low', { Entity e -> false } as Predicate)
                    .step('low-step', new TrailStep('low')) })
                .branch('high', { BranchDef<Entity, TestContext> b -> b
                    .condition('is-high', { Entity e -> true } as Predicate)
                    .step('high-step', new TrailStep('high')) }) }) })
        def entity = new Entity('s1')

        when:
        def result = sm.entity(entity).transitionTo('s2', new TestContext())

        then: 'the choice is the root action, so no synthetic level appears on the path'
        result.success
        entity.trail == ['high']
        result.executedPath*.toString() == ['route', 'route/high-step']
        applied == ['s2']
    }

    def 'a transition-attached choice falls through to its default branch'() {
        given:
        def applied = []
        def sm = build(applied, { smd -> },
            { t -> t.choice('route', { ChoiceDef<Entity, TestContext> cs -> cs
                .branch('never', { BranchDef<Entity, TestContext> b -> b
                    .condition('no', { Entity e -> false } as Predicate)
                    .step('unreached', new TrailStep('unreached')) })
                .defaultBranch({ DefaultBranchDef<Entity, TestContext> d ->
                    d.step('fallback', new TrailStep('fallback')) }) }) })
        def entity = new Entity('s1')

        when:
        def result = sm.entity(entity).transitionTo('s2', new TestContext())

        then:
        result.success
        entity.trail == ['fallback']
        result.executedPath*.toString() == ['route', 'route/fallback']
    }

    def 'a transition-attached choice under ERROR fails the transition when nothing matches'() {
        given:
        def applied = []
        def sm = build(applied, { smd -> },
            { t -> t.choice('route', { ChoiceDef<Entity, TestContext> cs -> cs
                .withNoMatchBehavior(NoMatchBehavior.ERROR)
                .branch('never', { BranchDef<Entity, TestContext> b -> b
                    .condition('no', { Entity e -> false } as Predicate)
                    .step('unreached', new TrailStep('unreached')) }) }) })
        def entity = new Entity('s1')

        when:
        def result = sm.entity(entity).transitionTo('s2', new TestContext())

        then: 'the choice is the root action, so its failure is the transition failure'
        !result.success
        result.error.message.contains("'route'")
        entity.trail.isEmpty()
        applied.isEmpty()
    }

    def "a transition-attached choice's branch runs a registration"() {
        given:
        def applied = []
        def sm = build(applied, { smd -> smd.step('sm-level', new TrailStep('sm-level')) },
            { t -> t.choice('route', { ChoiceDef<Entity, TestContext> cs -> cs
                .branch('never', { BranchDef<Entity, TestContext> b -> b
                    .condition('no', { Entity e -> false } as Predicate)
                    .step('unreached', new TrailStep('unreached')) })
                .branch('taken', { BranchDef<Entity, TestContext> b -> b
                    .condition('yes', { Entity e -> true } as Predicate)
                    .step('own', new TrailStep('own'))
                    .run('sm-level') }) }) })
        def entity = new Entity('s1')

        when:
        def result = sm.entity(entity).transitionTo('s2', new TestContext())

        then:
        result.success
        entity.trail == ['own', 'sm-level']
        result.executedPath*.toString() == ['route', 'route/own', 'route/sm-level']
    }

    def 'a choice registered at SM level is referenced by id like any other action'() {
        given:
        def applied = []
        def sm = build(applied,
            { smd -> smd.choice('route', TestContext, { ChoiceDef<Entity, TestContext> cs -> cs
                .branch('never', { BranchDef<Entity, TestContext> b -> b
                    .condition('no', { Entity e -> false } as Predicate)
                    .step('unreached', new TrailStep('unreached')) })
                .branch('taken', { BranchDef<Entity, TestContext> b -> b
                    .condition('yes', { Entity e -> true } as Predicate)
                    .step('chosen', new TrailStep('chosen')) }) }) },
            { t -> t.operation('op', { OperationDef<Entity, TestContext> c -> c.run('route') }) })
        def entity = new Entity('s1')

        when:
        def result = sm.entity(entity).transitionTo('s2', new TestContext())

        then: 'the call site says nothing about which form it reached'
        result.success
        entity.trail == ['chosen']
        result.executedPath*.toString() == ['op', 'op/route', 'op/route/chosen']
    }

    def 'a registered choice can be attached to a transition by id'() {
        given:
        def applied = []
        def sm = build(applied,
            { smd -> smd.choice('route', TestContext, { ChoiceDef<Entity, TestContext> cs ->
                cs.branch('taken', { BranchDef<Entity, TestContext> b -> b
                    .condition('yes', { Entity e -> true } as Predicate)
                    .step('chosen', new TrailStep('chosen')) }) }) },
            { t -> t.run('route') })
        def entity = new Entity('s1')

        when:
        def result = sm.entity(entity).transitionTo('s2', new TestContext())

        then:
        result.success
        entity.trail == ['chosen']
        result.executedPath*.toString() == ['route', 'route/chosen']
    }

    def 'a registered choice matching nothing is named by the call site that reached it'() {
        given:
        def sm = build([],
                       { smd -> smd.choice('route', TestContext, { ChoiceDef<Entity, TestContext> cs -> cs
                .branch('never', { BranchDef<Entity, TestContext> b -> b
                    .condition('no', { Entity e -> false } as Predicate)
                    .step('unreached', new TrailStep('unreached')) })
                .withNoMatchBehavior(NoMatchBehavior.WARN) }) },
                       { t -> t
                .operation('first', { OperationDef<Entity, TestContext> c -> c.run('route') })
                .operation('second', { OperationDef<Entity, TestContext> c -> c.run('route') }) })
        def capture = LogCapture.start('org.transflux.execution.condition')

        when:
        def result = sm.entity(new Entity('s1')).transitionTo('s2', new TestContext())

        then: 'one id, two paths - each warning names the one that ran'
        result.success
        capture.messages().findAll { it.startsWith('Choice matched no branch') } == [
            'Choice matched no branch and has no default, actionPath=first/route',
            'Choice matched no branch and has no default, actionPath=second/route']

        cleanup:
        capture?.stop()
    }

    def 'a registered choice shares the action namespace'() {
        when:
        build([], { smd ->
            smd.step('clash', new TrailStep('step'))
            smd.choice('clash', TestContext, { ChoiceDef<Entity, TestContext> cs ->
                cs.branch('b', { BranchDef<Entity, TestContext> b -> b
                    .condition('yes', { Entity e -> true } as Predicate)
                    .step('inner', new TrailStep('inner')) }) })
        }, { t -> t.run('clash') })

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains('clash')
    }

    def 'a cycle through a registered choice is rejected'() {
        when: 'the choice is a cycle node like any other registered action'
        build([], { smd ->
            smd.choice('route', TestContext, { ChoiceDef<Entity, TestContext> cs ->
                cs.branch('b', { BranchDef<Entity, TestContext> b -> b
                    .condition('yes', { Entity e -> true } as Predicate)
                    .run('route') }) })
        }, { t -> t.run('route') })

        then:
        def e = thrown(TransfluxValidationException)
        e.message.endsWith('cycle detected: route -> route')
    }

    def 'a registered choice is named as one when a branch fails to resolve'() {
        when: 'the same def reported at a transition slot reads the same way here'
        build([], { smd ->
            smd.choice('route', TestContext, { ChoiceDef<Entity, TestContext> cs ->
                cs.branch('critical', { BranchDef<Entity, TestContext> b -> b
                    .condition('yes', { Entity e -> true } as Predicate)
                    .run('ghost') }) })
        }, { t -> t.run('route') })

        then:
        def e = thrown(TransfluxValidationException)
        e.message.startsWith("choice 'route' > branch 'critical'"
                                 + " references unknown action id 'ghost'")
    }

    private static StateMachine<Entity> build(List<String> applied,
                                              Consumer<StateMachineDefImpl<Entity>> smdRegistrations,
                                              Consumer<TransitionDef<Entity, TestContext>> transitionConfigurer) {
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .withStateApplier({ e, s -> applied.add(s); e.state = s } as StateApplier<Entity>)
        smdRegistrations.accept(smd)
        smd.state('s1')
            .transition('t', 's1', 's2', TestContext, transitionConfigurer)
            .state('s2')
        return smd.build()
    }
}
