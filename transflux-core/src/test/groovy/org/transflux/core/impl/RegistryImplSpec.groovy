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

import org.transflux.core.action.ActionKind
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.action.Step
import org.transflux.core.transition.Transition
import spock.lang.Specification

class RegistryImplSpec extends Specification {

    static class Entity { }

    static class Ctx { }

    static class NoopStep implements Step<Entity, Ctx> {
        @Override
        void execute(Entity entity, Ctx context, Transition transition) { }
    }

    static class OtherNoopStep implements Step<Entity, Ctx> {
        @Override
        void execute(Entity entity, Ctx context, Transition transition) { }
    }

    def 'get returns the registered component'() {
        given:
        def registry = new RegistryImpl<Entity>()
        def bound = BoundAction.<Entity, Ctx> of('s1', new NoopStep(), ActionKind.STEP)
        registry.register(new Component.Action<>('s1', Ctx, bound))

        expect:
        registry.get('s1').isPresent()
        registry.get('s1').get() instanceof Component.Action
        ((Component.Action) registry.get('s1').get()).bound() == bound
    }

    def 'ids returns every registered id'() {
        given:
        def registry = new RegistryImpl<Entity>()
        registry.register(new Component.Action<>('s1', Ctx,
            BoundAction.<Entity, Ctx> of('s1', new NoopStep(), ActionKind.STEP)))
        registry.register(new Component.Action<>('s2', Ctx,
            BoundAction.<Entity, Ctx> of('s2', new OtherNoopStep(), ActionKind.STEP)))

        expect:
        registry.ids() == ['s1', 's2'] as Set
        registry.get('s3').isEmpty()
    }

    def 'register rejects a different component under an id that is already taken'() {
        given:
        def registry = new RegistryImpl<Entity>()
        registry.register(new Component.Action<>('s1', Ctx,
            BoundAction.<Entity, Ctx> of('s1', new NoopStep(), ActionKind.STEP)))

        when:
        registry.register(new Component.Action<>('s1', Ctx,
            BoundAction.<Entity, Ctx> of('s1', new NoopStep(), ActionKind.STEP)))

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains('s1')
    }

    def 'register tolerates re-registering the same component instance under the same id'() {
        given:
        def registry = new RegistryImpl<Entity>()
        def component = new Component.Action<Entity, Ctx>('s1', Ctx,
            BoundAction.<Entity, Ctx> of('s1', new NoopStep(), ActionKind.STEP))
        registry.register(component)

        when:
        registry.register(component)

        then:
        notThrown(TransfluxValidationException)
        registry.ids() == ['s1'] as Set
    }

    def 'register rejects when the same id is already taken by a different component kind'() {
        given:
        def registry = new RegistryImpl<Entity>()
        registry.register(new Component.Action<>('id-x', Ctx,
            BoundAction.<Entity, Ctx> of('id-x', new NoopStep(), ActionKind.STEP)))

        when:
        registry.register(new Component.Action<>('id-x', Ctx,
            BoundAction.<Entity, Ctx> of('id-x', new OtherNoopStep(), ActionKind.OPERATION)))

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains('id-x')
    }
}
