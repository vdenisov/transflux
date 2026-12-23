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

package org.transflux.core.transition

import org.transflux.core.exception.TransfluxValidationException
import spock.lang.Specification

class CompensationFailureSpec extends Specification {

    def 'a missing #component is refused'() {
        when:
        new CompensationFailure(path, error)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == message

        where:
        component | path                 | error                  || message
        'path'    | null                 | new RuntimeException() || 'Path cannot be null'
        'error'   | ActionPath.of('op')  | null                   || 'Error cannot be null'
    }

    def 'toString names the path and the error type, never the message'() {
        when:
        def s = new CompensationFailure(ActionPath.of('op', 'undo'), new IllegalStateException('SECRET')).toString()

        then:
        s == 'op/undo:java.lang.IllegalStateException'
    }
}
