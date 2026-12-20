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

package org.transflux.core.impl;

import org.transflux.core.action.Compensation;
import org.transflux.core.exception.TransfluxValidationException;

import java.util.ArrayList;
import java.util.List;

import static org.transflux.core.Preconditions.requireNotNull;

/**
 * Shared implementation and storage for the compensation surface every action def exposes: the
 * unconditional {@code withCompensation} fallback and the ordered {@code forException} routes.
 * <p>
 * Every owning def declares one sink and implements its public methods as one-line delegates, so
 * validation order, argument labels, the configurer guard and the build-time checks are written
 * once. Every authoring form shares one sink, declared on their common base {@code ActionDefImpl}.
 * This mirrors {@link ActionListenerSink} exactly, and for the same reason.
 *
 * @param <T> the entity type the surrounding state machine manages
 * @param <C> the context type the owning action runs against
 * @param <D> the def interface returned by every overload, for fluent chaining
 */
final class CompensationSink<T, C, D> {

    private final ConfigurableDefImpl owner;
    private final D self;

    private final InstanceSource<Compensation<? super T, ? super C>> fallback;
    private final List<BoundCompensationRoute<T, C>> routes = new ArrayList<>();

    /**
     * Creates a sink for one action def.
     *
     * @param owner the def whose configurer guard gates every registration
     * @param self the value every setter returns
     */
    CompensationSink(ConfigurableDefImpl owner, D self) {
        this.owner = owner;
        this.self = self;
        this.fallback = new InstanceSource<>(Loggers.BUILD_VALIDATION, "Compensation source",
                                             owner.positionLabel());
    }

    D withCompensationInstance(Compensation<? super T, ? super C> compensation) {
        owner.requireConfigurerActive("withCompensation");
        requireNotNull(compensation, "Compensation");
        if (routes.stream().anyMatch(route -> route.exceptionType() == Throwable.class)) {
            throw unreachableFallback();
        }
        fallback.setInstance(compensation);
        return self;
    }

    D forException(Class<? extends Throwable> exceptionType, Compensation<? super T, ? super C> compensation) {
        owner.requireConfigurerActive("forException");
        requireNotNull(exceptionType, "Compensation route exception type");
        requireNotNull(compensation, "Compensation route compensation");
        // Nothing is rolled back after one of these, so the route could never match.
        if (VirtualMachineError.class.isAssignableFrom(exceptionType)) {
            throw new TransfluxValidationException(
                "Compensation route on " + owner.positionLabel() + " is declared for "
                    + exceptionType.getName() + ", which can never match: no rollback runs after a"
                    + " VirtualMachineError");
        }
        for (BoundCompensationRoute<T, C> earlier : routes) {
            if (earlier.exceptionType().isAssignableFrom(exceptionType)) {
                throw new TransfluxValidationException(
                    "Compensation route on " + owner.positionLabel() + " for " + exceptionType.getName()
                        + " can never match: the route for " + earlier.exceptionType().getName()
                        + " declared before it answers first");
            }
        }

        // Only Throwable is provable: a route on Exception still misses an Error.
        if (exceptionType == Throwable.class && fallback.isSet()) {
            throw unreachableFallback();
        }

        routes.add(new BoundCompensationRoute<>(exceptionType, compensation));
        return self;
    }

    /**
     * Resolves the declared compensation surface into the table the rollback stack carries.
     *
     * @return the table, or {@code null} when the def declared nothing at all
     */
    BoundCompensationRouter<T, C> buildRouter() {
        Compensation<? super T, ? super C> declaredFallback = fallback.resolveOptional("Compensation");

        if (routes.isEmpty()) {
            return declaredFallback == null ? null : BoundCompensationRouter.always(declaredFallback);
        }

        if (Loggers.BUILD_BINDING.isDebugEnabled()) {
            Loggers.BUILD_BINDING.debug("Compensation routes bound, owner={}, routes={}",
                                        owner.positionLabel(), routes.size());
        }

        return new BoundCompensationRouter<>(routes, declaredFallback);
    }

    private TransfluxValidationException unreachableFallback() {
        return new TransfluxValidationException("Compensation fallback on " + owner.positionLabel()
            + " can never run: the route for " + Throwable.class.getName() + " answers every failure");
    }

}
