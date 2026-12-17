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

package org.transflux.core.state;

/**
 * Represents a state in the state machine with associated metadata and behavior.
 * <p>
 * States are characterized by their transition patterns rather than explicit types:
 * <ul>
 * <li><b>Initial states</b> have no incoming transitions and serve as entry points where entities begin their lifecycle</li>
 * <li><b>Terminal states</b> have no outgoing transitions and represent final states in the entity lifecycle</li>
 * <li><b>Intermediate states</b> can have both incoming and outgoing transitions</li>
 * </ul>
 */
public interface State {

    /**
     * Returns this state's id - the one it was declared under.
     *
     * @return the id; never {@code null} or blank
     */
    String getId();
}
