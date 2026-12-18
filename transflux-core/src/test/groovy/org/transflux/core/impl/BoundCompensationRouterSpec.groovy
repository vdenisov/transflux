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
//file:noinspection GroovyPointlessBoolean

package org.transflux.core.impl

import org.transflux.core.action.Compensation
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.transition.ActionPath
import spock.lang.Specification

class BoundCompensationRouterSpec extends Specification {

    private static final ActionPath PATH = ActionPath.of('act')

    def 'always() builds a router with no routes and the supplied fallback'() {
        given:
        def compensation = noop()

        when:
        def router = BoundCompensationRouter.always(compensation)

        then:
        router.routes().isEmpty()
        router.fallback().is(compensation)
        router.select(new RuntimeException(), PATH).is(compensation)
    }

    def 'always() rejects a null compensation'() {
        when:
        BoundCompensationRouter.always(null)

        then:
        thrown(TransfluxValidationException)
    }

    def 'a route matches instances of its exception type'() {
        given:
        def compensation = noop()
        def router = router([route(IllegalStateException, compensation)], null)

        expect:
        router.select(new IllegalStateException(), PATH).is(compensation)
    }

    def 'a route matches subclasses of its exception type'() {
        given:
        def compensation = noop()
        def router = router([route(RuntimeException, compensation)], null)

        expect:
        router.select(new IllegalArgumentException(), PATH).is(compensation)
    }

    def 'the first matching route wins, in declaration order'() {
        given:
        def first = noop()
        def second = noop()
        def router = router([route(RuntimeException, first),
                             route(IllegalStateException, second)], null)

        expect: 'the broader route was declared first, so it shadows the narrower one'
        router.select(new IllegalStateException(), PATH).is(first)
    }

    def 'the fallback answers when no route matches'() {
        given:
        def fallback = noop()
        def router = router([route(IllegalStateException, noop())], fallback)

        expect:
        router.select(new IllegalArgumentException(), PATH).is(fallback)
    }

    def 'nothing answers when no route matches and there is no fallback'() {
        given:
        def router = router([route(IllegalStateException, noop())], null)

        expect:
        router.select(new IllegalArgumentException(), PATH) == null
    }

    def 'the router copies the route list it was handed'() {
        given:
        def mutable = [route(IllegalStateException, noop())]
        def router = router(mutable, null)

        when:
        mutable.clear()

        then:
        router.routes().size() == 1
    }

    def 'a route rejects a null exception type or compensation'() {
        when:
        route(exceptionType, compensation)

        then:
        thrown(TransfluxValidationException)

        where:
        exceptionType         | compensation
        null                  | { e, c, f -> } as Compensation
        IllegalStateException | null
    }

    private static Compensation noop() {
        return { e, c, f -> } as Compensation
    }

    private static BoundCompensationRoute route(Class exceptionType, Compensation compensation) {
        return new BoundCompensationRoute(exceptionType, compensation)
    }

    private static BoundCompensationRouter router(List routes, Compensation fallback) {
        return new BoundCompensationRouter(routes, fallback)
    }
}
