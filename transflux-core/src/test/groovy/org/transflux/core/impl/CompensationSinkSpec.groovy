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
import org.transflux.core.action.Step
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.transition.Transition
import spock.lang.Specification

import java.util.function.Predicate

/**
 * The sink's build-time rules. Runtime selection lives on {@code BoundCompensationRouterSpec}, and
 * end-to-end routing on {@code StateMachineImplExceptionRoutingSpec}.
 */
class CompensationSinkSpec extends Specification {

    static class NoopStep implements Step<Object, Object> {
        @Override
        void execute(Object entity, Object context, Transition transition) {
        }
    }

    static class NoopCompensation implements Compensation<Object, Object> {
        @Override
        void compensate(Object entity, Object context, Throwable failure) {
        }
    }

    def 'a def that declared nothing builds no table at all'() {
        given:
        def def_ = openStep()

        expect:
        def_.buildBound(BuildFixtures.standaloneBuild()).compensationRouter() == null
    }

    def 'a bare withCompensation builds a routeless table'() {
        given:
        def compensation = new NoopCompensation()
        def def_ = openStep()
        def_.withCompensation(compensation)

        when:
        def router = def_.buildBound(BuildFixtures.standaloneBuild()).compensationRouter()

        then:
        router.routes().isEmpty()
        router.fallback().is(compensation)
    }

    def 'routes are bound in declaration order'() {
        given:
        def def_ = openStep()
        def_.forException(IllegalStateException, new NoopCompensation())
            .forException(IllegalArgumentException, new NoopCompensation())

        when:
        def router = def_.buildBound(BuildFixtures.standaloneBuild()).compensationRouter()

        then:
        router.routes()*.exceptionType() == [IllegalStateException, IllegalArgumentException]
        router.fallback() == null
    }

    def 'routes and a fallback ride on one table'() {
        given:
        def fallback = new NoopCompensation()
        def def_ = openStep()
        def_.forException(IllegalStateException, new NoopCompensation())
            .withCompensation(fallback)

        when:
        def router = def_.buildBound(BuildFixtures.standaloneBuild()).compensationRouter()

        then:
        router.routes().size() == 1
        router.fallback().is(fallback)
    }

    def 'a route declared after one for #earlier is refused, naming the owner and both types'() {
        given:
        def def_ = openStep()
        def_.forException(earlier, new NoopCompensation())

        when:
        def_.forException(IllegalStateException, new NoopCompensation())

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "Compensation route on step 's1' for ${IllegalStateException.name} can never match:" +
            " the route for ${earlier.name} declared before it answers first"

        where:
        earlier << [RuntimeException, IllegalStateException]
    }

    def 'a route refused on a step declared in place names its position'() {
        given:
        def def_ = StepDefImpl.<Object, Object>inPlace('s1', OperationDefImpl.transitionBody('t', new SiblingIds("transition 't'")))
        def_.beginConfigurer()
        def_.forException(RuntimeException, new NoopCompensation())

        when:
        def_.forException(IllegalStateException, new NoopCompensation())

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "Compensation route on transition 't' > step 's1' for ${IllegalStateException.name} can never" +
            " match: the route for ${RuntimeException.name} declared before it answers first"
    }

    def 'a route is refused without its compensation'() {
        when:
        openStep().forException(IllegalStateException, null)

        then:
        thrown(TransfluxValidationException)
    }

    def 'a fallback beside a Throwable route is refused, #order'() {
        when:
        declare(openStep())

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "Compensation fallback on step 's1' can never run: the route for java.lang.Throwable" +
            " answers every failure"

        where:
        order            | declare
        'fallback first' | { d -> d.withCompensation(new NoopCompensation()).forException(Throwable, new NoopCompensation()) }
        'route first'    | { d -> d.forException(Throwable, new NoopCompensation()).withCompensation(new NoopCompensation()) }
    }

    def 'a fallback behind an Exception route is accepted: that route can still miss'() {
        given:
        def def_ = openStep()
        def_.withCompensation(new NoopCompensation())
            .forException(Exception, new NoopCompensation())

        expect:
        def_.buildBound(BuildFixtures.standaloneBuild()).compensationRouter().fallback() != null
    }

    def 'a narrower route declared first, or an unrelated one, is accepted'() {
        given:
        def def_ = openStep()
        def_.forException(IllegalStateException, new NoopCompensation())
            .forException(RuntimeException, new NoopCompensation())
            .forException(Error, new NoopCompensation())

        expect:
        def_.buildBound(BuildFixtures.standaloneBuild()).compensationRouter().routes()*.exceptionType() ==
            [IllegalStateException, RuntimeException, Error]
    }

    def 'the choice drives the same sink as the other authoring forms'() {
        given:
        def fallback = new NoopCompensation()
        def cond = new ChoiceDefImpl<Object, Object>('c1', null)
        cond.beginConfigurer()
        cond.branch('b', { it.condition('b-cond', { e -> true } as Predicate).run('x') })
            .withCompensation(fallback)
            .forException(IllegalStateException, new NoopCompensation())

        when:
        def router = cond.buildBound(BuildFixtures.standaloneBuild()).compensationRouter()

        then:
        router.routes()*.exceptionType() == [IllegalStateException]
        router.fallback().is(fallback)
    }

    private static StepDefImpl<Object, Object> openStep() {
        def def_ = new StepDefImpl<Object, Object>('s1', Object)
        def_.beginConfigurer()
        def_.using(new NoopStep())
        return def_
    }
}
