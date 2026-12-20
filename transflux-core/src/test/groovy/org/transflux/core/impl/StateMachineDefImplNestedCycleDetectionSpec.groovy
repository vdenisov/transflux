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

import org.transflux.core.ContextScope
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.action.BranchDef
import org.transflux.core.action.ChoiceDef
import org.transflux.core.action.DefaultBranchDef
import org.transflux.core.action.OperationDef
import org.transflux.core.action.Step
import org.transflux.core.state.StateResolver
import org.transflux.core.transition.Transition
import spock.lang.Specification

import java.util.function.Predicate

class StateMachineDefImplNestedCycleDetectionSpec extends Specification {

    static class Entity {
        String state

        Entity(String state) {
            this.state = state
        }
    }

    static class Ctx { }

    static class NoopStep implements Step<Entity, Ctx> {
        @Override
        void execute(Entity entity, Ctx context, Transition transition) { }
    }

    def 'composite referring to itself by id is rejected with a clear cycle message'() {
        given:
        def smd = baseDef()
        smd.forContext(Ctx, { ContextScope<Entity, Ctx> scope ->
            scope.operation('a', { OperationDef<Entity, Ctx> c ->
                c.step('placeholder', new NoopStep()).run('a')   // self-reference
            })
        })

        when:
        smd.build()

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains('cycle')
        e.message.contains('a')
    }

    def 'two composites referring to each other (A -> B -> A) are rejected, naming both'() {
        given:
        def smd = baseDef()
        smd.forContext(Ctx, { ContextScope<Entity, Ctx> scope ->
            scope.operation('a', { OperationDef<Entity, Ctx> c ->
                c.step('placeholder-a', new NoopStep()).run('b')
            }).operation('b', { OperationDef<Entity, Ctx> c ->
                c.step('placeholder-b', new NoopStep()).run('a')
            })
        })

        when:
        smd.build()

        then:
        def e = thrown(TransfluxValidationException)
        e.message.endsWith('cycle detected: a -> b -> a')
    }

    def 'three composites forming A -> B -> C -> A are rejected, naming the whole path'() {
        given:
        def smd = baseDef()
        smd.forContext(Ctx, { ContextScope<Entity, Ctx> scope ->
            scope.operation('a', { OperationDef<Entity, Ctx> c ->
                c.step('pa', new NoopStep()).run('b')
            }).operation('b', { OperationDef<Entity, Ctx> c ->
                c.step('pb', new NoopStep()).run('c')
            }).operation('c', { OperationDef<Entity, Ctx> c ->
                c.step('pc', new NoopStep()).run('a')
            })
        })

        when:
        smd.build()

        then: 'every node on the path is named, in the order the definition reads'
        def e = thrown(TransfluxValidationException)
        e.message.endsWith('cycle detected: a -> b -> c -> a')
    }

    def 'acyclic composite chain A -> B is accepted'() {
        given:
        def smd = baseDef()
        smd.forContext(Ctx, { ContextScope<Entity, Ctx> scope ->
            scope.operation('b', { OperationDef<Entity, Ctx> c ->
                c.step('pb', new NoopStep())
            }).operation('a', { OperationDef<Entity, Ctx> c ->
                c.step('pa', new NoopStep()).run('b')
            })
        })

        when:
        def sm = smd.build()

        then:
        sm != null
    }

    def 'a composite whose choice branch references it back is rejected'() {
        given: 'a branch member dispatches through the same path a container member does'
        def smd = baseDef()
        smd.forContext(Ctx, { ContextScope<Entity, Ctx> scope ->
            scope.operation('a', { OperationDef<Entity, Ctx> c ->
                c.choice('route', { ChoiceDef<Entity, Ctx> cs ->
                    cs.branch('only', { BranchDef<Entity, Ctx> b ->
                        b.condition('always', { Entity e -> true } as Predicate).run('a')
                    })
                })
            })
        })

        when:
        smd.build()

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains('cycle')
        e.message.contains('a')
    }

    def 'a cycle closed through two composites via a branch is rejected'() {
        given:
        def smd = baseDef()
        smd.forContext(Ctx, { ContextScope<Entity, Ctx> scope ->
            scope.operation('a', { OperationDef<Entity, Ctx> c ->
                c.choice('route', { ChoiceDef<Entity, Ctx> cs ->
                    cs.branch('only', { BranchDef<Entity, Ctx> b ->
                        b.condition('always', { Entity e -> true } as Predicate).run('b')
                    })
                })
            }).operation('b', { OperationDef<Entity, Ctx> c ->
                c.step('pb', new NoopStep()).run('a')
            })
        })

        when:
        smd.build()

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains('cycle')
    }

    def 'a cycle closed through a default branch is rejected too'() {
        given: 'the default branch is a member list like any other, and is easy to miss in the walk'
        def smd = baseDef()
        smd.forContext(Ctx, { ContextScope<Entity, Ctx> scope ->
            scope.operation('a', { OperationDef<Entity, Ctx> c ->
                c.choice('route', { ChoiceDef<Entity, Ctx> cs ->
                    cs.branch('never', { BranchDef<Entity, Ctx> b ->
                        b.condition('nope', { Entity e -> false } as Predicate)
                         .step('unreached', new NoopStep())
                    }).defaultBranch({ DefaultBranchDef<Entity, Ctx> d -> d.run('a') })
                })
            })
        })

        when:
        smd.build()

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains('cycle')
    }

    def 'a branch referencing another composite acyclically still builds'() {
        given:
        def smd = baseDef()
        smd.forContext(Ctx, { ContextScope<Entity, Ctx> scope ->
            scope.operation('b', { OperationDef<Entity, Ctx> c ->
                c.step('pb', new NoopStep())
            }).operation('a', { OperationDef<Entity, Ctx> c ->
                c.choice('route', { ChoiceDef<Entity, Ctx> cs ->
                    cs.branch('only', { BranchDef<Entity, Ctx> b ->
                        b.condition('always', { Entity e -> true } as Predicate).run('b')
                    })
                })
            })
        })

        when:
        def sm = smd.build()

        then:
        sm != null
    }

    def 'a container declared in place naming itself reaches nothing, so no cycle can form'() {
        given: 'an id declared in place is referenced by nothing, its own members included'
        def smd = baseDef()
        smd.forContext(Ctx, { ContextScope<Entity, Ctx> scope ->
            scope.operation('a', { OperationDef<Entity, Ctx> c ->
                c.operation('inner', { OperationDef<Entity, Ctx> nested -> nested.run('inner') })
            })
        })

        when:
        smd.build()

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "operation 'a' > operation 'inner' references unknown action id 'inner': a reference reaches registered actions only, and an action declared in place is referenced by nothing"
    }

    def 'a choice declared in place named from its own branch reaches nothing'() {
        given:
        def smd = baseDef()
        smd.forContext(Ctx, { ContextScope<Entity, Ctx> scope ->
            scope.operation('a', { OperationDef<Entity, Ctx> c ->
                c.choice('route', { ChoiceDef<Entity, Ctx> cs ->
                    cs.branch('base', { BranchDef<Entity, Ctx> b ->
                        b.condition('always', { Entity e -> true } as Predicate).run('route')
                    })
                })
            })
        })

        when:
        smd.build()

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "operation 'a' > choice 'route' > branch 'base' references unknown action id 'route': a reference reaches registered actions only, and an action declared in place is referenced by nothing"
    }

    def 'a cycle closed from inside an inline container back to its enclosing one is rejected'() {
        given:
        def smd = baseDef()
        smd.forContext(Ctx, { ContextScope<Entity, Ctx> scope ->
            scope.operation('a', { OperationDef<Entity, Ctx> c ->
                c.operation('inner', { OperationDef<Entity, Ctx> nested -> nested.run('a') })
            })
        })

        when:
        smd.build()

        then: 'the enclosing container is named; the nested one is not, and that is the known limit'
        // A container's edges include its whole subtree's, so the closing edge is attributed to
        // the outermost container rather than to `inner`, which shortens the path. Naming `inner`
        // would need structural parent-to-child edges instead of the transitive edge set.
        def e = thrown(TransfluxValidationException)
        e.message.endsWith('cycle detected: a -> a')
    }

    def 'an inline container referencing an SM-level container acyclically still builds'() {
        given:
        def smd = baseDef()
        smd.forContext(Ctx, { ContextScope<Entity, Ctx> scope ->
            scope.step('leaf', { Entity e, Ctx c, t -> } as Step)
            scope.operation('b', { OperationDef<Entity, Ctx> c -> c.run('leaf') })
            scope.operation('a', { OperationDef<Entity, Ctx> c ->
                c.operation('inner', { OperationDef<Entity, Ctx> nested -> nested.run('b') })
            })
        })

        when:
        smd.build()

        then:
        noExceptionThrown()
    }

    def 'a container declared in place on a transition naming itself reaches nothing'() {
        given:
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .state('s1')
            .transition('t', 's1', 's2', Ctx, { t ->
                t.operation('attached', { OperationDef<Entity, Ctx> c ->
                    c.operation('inner', { OperationDef<Entity, Ctx> nested -> nested.run('inner') })
                })
            })
            .state('s2')

        when:
        smd.build()

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "transition 't' > operation 'attached' > operation 'inner' references unknown action id 'inner': a reference reaches registered actions only, and an action declared in place is referenced by nothing"
    }

    def 'an operation declared on a transition naming itself reaches nothing'() {
        given:
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
        smd.state('s1')
            .transition('t', 's1', 's2', Ctx, { t ->
                t.operation('a', { OperationDef<Entity, Ctx> c -> c.run('a') })
            })
        smd.state('s2')

        when:
        smd.build()

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "transition 't' > operation 'a' references unknown action id 'a': a reference reaches registered actions only, and an action declared in place is referenced by nothing"
    }

    private static StateMachineDefImpl<Entity> baseDef() {
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .state('s1')
            .transition('t', 's1', 's2', {})
            .state('s2')
        return smd
    }
}
