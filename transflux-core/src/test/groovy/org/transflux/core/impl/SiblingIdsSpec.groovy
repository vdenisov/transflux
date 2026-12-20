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
import spock.lang.Specification

class SiblingIdsSpec extends Specification {

    static final String DUPLICATE = "Step id 'x' is already declared in place in operation 'op'; an action declared" +
        ' in place is named by its path, so its id is unique among the actions under its parent - give one of them' +
        ' another id'

    static final String BOTH = "operation 'op' runs 'x' by reference and declares an action 'x' in place; both" +
        ' would report the same path, so give the one declared in place another id'

    def 'distinct ids are declared and referenced freely'() {
        given:
        def ids = new SiblingIds("operation 'op'")

        when:
        ids.declare('a', 'Step')
        ids.declare('b', 'Choice')
        ids.reference('c')
        ids.reference('c')

        then:
        noExceptionThrown()
    }

    def 'an id is refused where it would give two actions one path: #scenario'() {
        given:
        def ids = new SiblingIds("operation 'op'")

        when:
        calls.each { it.call(ids) }

        then:
        def e = thrown(TransfluxValidationException)
        e.message == expected

        where:
        scenario                 | calls                                                             || expected
        'declared twice'         | [{ it.declare('x', 'Operation') }, { it.declare('x', 'Step') }]   || DUPLICATE
        'referenced, declared'   | [{ it.reference('x') }, { it.declare('x', 'Step') }]              || BOTH
        'declared, referenced'   | [{ it.declare('x', 'Step') }, { it.reference('x') }]              || BOTH
    }
}
