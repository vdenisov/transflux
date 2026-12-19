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

import org.transflux.core.action.ActionListener
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.state.StateListener
import org.transflux.core.transition.TransitionListener
import spock.lang.Specification

/**
 * The async declaration all three listener defs share, and that it reaches each bound listener.
 */
class ListenerDefImplSpec extends Specification {

    def '#kind listener is synchronous unless declared otherwise'() {
        given:
        def listenerDef = configured(factory)

        expect:
        !listenerDef.isAsync()
        !listenerDef.buildBoundListener().async()

        where:
        kind         | factory
        'state'      | { stateListener() }
        'transition' | { transitionListener() }
        'action'     | { actionListener() }
    }

    def 'withAsync() on a #kind listener reaches the bound listener'() {
        given:
        def listenerDef = configured(factory)

        when:
        listenerDef.withAsync()

        then:
        listenerDef.buildBoundListener().async()

        where:
        kind         | factory
        'state'      | { stateListener() }
        'transition' | { transitionListener() }
        'action'     | { actionListener() }
    }

    def 'withAsync after the configurer returned throws naming the listener'() {
        given:
        def listenerDef = configured { actionListener() }
        listenerDef.endConfigurer()

        when:
        listenerDef.withAsync()

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains("action listener 'l1'")
        e.message.contains('after its configurer has returned')
    }

    private static ListenerDefImpl configured(Closure<ListenerDefImpl> factory) {
        def listenerDef = factory.call()
        listenerDef.beginConfigurer()
        return listenerDef
    }

    private static StateListenerDefImpl stateListener() {
        def listenerDef = new StateListenerDefImpl<Object>('l1')
        listenerDef.beginConfigurer()
        listenerDef.using({ e, c, change -> } as StateListener)
        listenerDef.endConfigurer()
        return listenerDef
    }

    private static TransitionListenerDefImpl transitionListener() {
        def listenerDef = new TransitionListenerDefImpl<Object, Object>('l1')
        listenerDef.beginConfigurer()
        listenerDef.using({ e, c, execution -> } as TransitionListener)
        listenerDef.endConfigurer()
        return listenerDef
    }

    private static ActionListenerDefImpl actionListener() {
        def listenerDef = new ActionListenerDefImpl<Object, Object>('l1')
        listenerDef.beginConfigurer()
        listenerDef.using({ e, c, execution -> } as ActionListener)
        listenerDef.endConfigurer()
        return listenerDef
    }
}
