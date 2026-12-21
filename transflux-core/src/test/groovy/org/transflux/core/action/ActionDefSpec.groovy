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

package org.transflux.core.action

import spock.lang.Specification

import java.lang.reflect.ParameterizedType
import java.lang.reflect.TypeVariable

/**
 * The surface every action form shares lives on {@link ActionDef} alone, so a declaration added
 * there reaches all three forms and none of them has to redeclare it to keep its chain type.
 */
class ActionDefSpec extends Specification {

    def '#type.simpleName binds SELF to itself'() {
        when:
        def parent = type.genericInterfaces.find {
            it instanceof ParameterizedType && it.rawType == ActionDef
        } as ParameterizedType

        then:
        parent != null
        (parent.actualTypeArguments[2] as ParameterizedType).rawType == type

        where:
        type << [StepDef, OperationDef, ChoiceDef]
    }

    def 'every setter ActionDef declares returns SELF'() {
        when:
        def setters = ActionDef.declaredMethods.findAll { !it.synthetic && !(it.name in ['getId', 'getContextType']) }

        then:
        setters.size() == 18
        setters.every { it.genericReturnType instanceof TypeVariable && it.genericReturnType.name == 'SELF' }
    }

    def '#type.simpleName redeclares nothing ActionDef declares'() {
        expect:
        type.declaredMethods.findAll { !it.synthetic }*.name.toSet()
            .intersect(ActionDef.declaredMethods*.name.toSet()).isEmpty()

        where:
        type << [StepDef, OperationDef, ChoiceDef]
    }
}
