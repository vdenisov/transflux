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

package org.transflux.core.trigger;

/**
 * Runtime view of a trigger: a named handle that initiates a transition, as a transition
 * listener's payload reports the one that fired. The gating it carries, if any, is applied when it
 * fires. One trigger may sit on several transitions - it is declared in place on one, or registered
 * once and attached by id wherever it is wanted - and stays one trigger. A manual trigger is
 * invoked through {@code entity(e).fire(triggerId)}.
 */
public interface Trigger {

    /**
     * Returns the unique identifier of this trigger. Trigger ids are unique among the triggers of
     * a single state machine.
     *
     * @return the trigger id; never {@code null} or blank
     */
    String getId();
}
