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

import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.transition.TransitionExecution
import org.transflux.core.transition.TransitionListener
import org.transflux.core.transition.TransitionListenerDef
import org.transflux.core.transition.TransitionPhase
import spock.lang.Specification
import spock.lang.Unroll

import java.util.function.Consumer

import static org.transflux.core.transition.TransitionPhase.COMPLETE
import static org.transflux.core.transition.TransitionPhase.ERROR
import static org.transflux.core.transition.TransitionPhase.REJECTED
import static org.transflux.core.transition.TransitionPhase.START

class TransitionDefImplListenerSpec extends Specification {

    static class NoopListener implements TransitionListener<Object, Object> {
        @Override
        void onTransition(Object entity, Object context, TransitionExecution<Object> execution) {
        }
    }

    @Unroll
    def '#hook in the #form form registers a listener on that hook'() {
        given:
        def td = transition()

        when:
        declare.call(td)

        then:
        listeners.call(td)*.id() == ['l1']
        listeners.call(td).first().declared().buildBoundListener().listener() != null

        and: 'the other hooks stay empty'
        TransitionPhase.values().collect { td.getListeners(it).size() }.sum() == 1

        where:
        hook         | form         | declare                                     | listeners
        'onStart'    | 'instance'   | { it.onStart('l1', new NoopListener()) }    | { it.getListeners(START) }
        'onStart'    | 'configurer' | { it.onStart('l1', usingNoop()) }           | { it.getListeners(START) }
        'onComplete' | 'instance'   | { it.onComplete('l1', new NoopListener()) } | { it.getListeners(COMPLETE) }
        'onComplete' | 'configurer' | { it.onComplete('l1', usingNoop()) }        | { it.getListeners(COMPLETE) }
        'onError'    | 'instance'   | { it.onError('l1', new NoopListener()) }    | { it.getListeners(ERROR) }
        'onError'    | 'configurer' | { it.onError('l1', usingNoop()) }           | { it.getListeners(ERROR) }
        'onRejected' | 'instance'   | { it.onRejected('l1', new NoopListener()) } | { it.getListeners(REJECTED) }
        'onRejected' | 'configurer' | { it.onRejected('l1', usingNoop()) }        | { it.getListeners(REJECTED) }
    }

    def '#hook by id attaches a reference on that hook alone'() {
        given:
        def td = transition()

        when:
        td."$hook"('audit')

        then:
        TransitionPhase.values().collectEntries { [it, td.getListeners(it)*.id()] } ==
            TransitionPhase.values().collectEntries { [it, it == phase ? ['audit'] : []] }
        td.getListeners(phase).first().isReference()

        where:
        phase << TransitionPhase.values()
        hook = 'on' + phase.name().toLowerCase().capitalize()
    }

    def 'listeners are kept in declaration order'() {
        given:
        def td = transition()

        when:
        td.onStart('first', new NoopListener())
          .onStart('second', new NoopListener())
          .onStart('third', new NoopListener())

        then:
        td.getListeners(START)*.id() == ['first', 'second', 'third']
    }

    @Unroll
    def '#hook rejects a blank listener id'() {
        given:
        def td = transition()

        when:
        action.call(td)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == 'Transition listener ID cannot be null or blank'

        where:
        hook             | action
        'onStart'        | { it.onStart('  ', new NoopListener()) }
        'onStart-cfg'    | { it.onStart('  ', usingNoop()) }
        'onComplete'     | { it.onComplete('  ', new NoopListener()) }
        'onComplete-cfg' | { it.onComplete('  ', usingNoop()) }
        'onError'        | { it.onError('  ', new NoopListener()) }
        'onError-cfg'    | { it.onError('  ', usingNoop()) }
        'onRejected'     | { it.onRejected('  ', new NoopListener()) }
        'onRejected-cfg' | { it.onRejected('  ', usingNoop()) }
        'onRejected-ref' | { it.onRejected('  ') }
    }

    @Unroll
    def 'post-configurer #hook throws naming the transition'() {
        given:
        def td = transition()
        td.endConfigurer()

        when:
        action.call(td)

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains("transition 't1'")
        e.message.contains('after its configurer has returned')

        where:
        hook             | action
        'onStart'        | { it.onStart('l1', new NoopListener()) }
        'onStart-cfg'    | { it.onStart('l1', usingNoop()) }
        'onComplete'     | { it.onComplete('l1', new NoopListener()) }
        'onComplete-cfg' | { it.onComplete('l1', usingNoop()) }
        'onError'        | { it.onError('l1', new NoopListener()) }
        'onError-cfg'    | { it.onError('l1', usingNoop()) }
        'onRejected'     | { it.onRejected('l1', new NoopListener()) }
        'onRejected-cfg' | { it.onRejected('l1', usingNoop()) }
        'onRejected-ref' | { it.onRejected('l1') }
    }

    private static TransitionDefImpl<Object, Object> transition() {
        def td = new TransitionDefImpl<Object, Object>('t1', ['s1'], 's2', Object)
        td.beginConfigurer()
        return td
    }

    private static Consumer<TransitionListenerDef<Object, Object>> usingNoop() {
        return { TransitionListenerDef l -> l.using(new NoopListener()) } as Consumer
    }
}
