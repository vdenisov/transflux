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

package org.transflux.core.condition

import org.transflux.core.exception.TransfluxValidationException
import spock.lang.Specification

import static org.transflux.core.condition.Expression.spel

class ExpressionSpec extends Specification {

    def 'spel keeps the text as written'() {
        expect:
        spel(' #entity.value > 0 ').text() == ' #entity.value > 0 '
    }

    def 'two expressions of one text are equal'() {
        expect:
        spel('a > 0') == spel('a > 0')
        spel('a > 0').hashCode() == spel('a > 0').hashCode()
        spel('a > 0') != spel('a > 1')
    }

    def 'spel refuses #text.inspect()'() {
        when:
        spel(text)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == 'Expression cannot be null or blank'

        where:
        text << [null, '', '   ']
    }
}
