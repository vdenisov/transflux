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

/**
 * What a spec needs to build a def outside a state machine.
 */
final class BuildFixtures {

    private BuildFixtures() {
    }

    /** A build with no registrations to resolve a reference against and no expression evaluator. */
    static <T> BuildContext<T> standaloneBuild() {
        return new BuildContext<T>(standaloneListeners(), null, [:])
    }

    /** A listener resolver over an empty definition, so a reference fails. */
    static <T> ListenerRegistrations<T> standaloneListeners() {
        return new ListenerRegistrations<T>(new StateMachineDefImpl<T>(Object))
    }

    /** Hook lists with no listener on any hook. */
    static <T, C> BoundTransitionListeners<T, C> noTransitionListeners() {
        return new BoundTransitionListeners<T, C>([], [], [], [])
    }
}
