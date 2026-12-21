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

package com.example.actions

import org.transflux.core.action.Step
import org.transflux.core.transition.Transition

// Inert classes the specification's YAML examples name, generic so the loader leaves their types to the runtime.

class AccountManagerAlertStep<T, C> implements Step<T, C> {
    @Override
    void execute(T entity, C context, Transition transition) {
    }
}

class AccountManagerNotificationStep<T, C> implements Step<T, C> {
    @Override
    void execute(T entity, C context, Transition transition) {
    }
}

class ActivateSubscriptionStep<T, C> implements Step<T, C> {
    @Override
    void execute(T entity, C context, Transition transition) {
    }
}

class BusinessHoursProcessingStep<T, C> implements Step<T, C> {
    @Override
    void execute(T entity, C context, Transition transition) {
    }
}

class CancelSubscriptionStep<T, C> implements Step<T, C> {
    @Override
    void execute(T entity, C context, Transition transition) {
    }
}

class ChargeCardStep<T, C> implements Step<T, C> {
    @Override
    void execute(T entity, C context, Transition transition) {
    }
}

class EscalateStep<T, C> implements Step<T, C> {
    @Override
    void execute(T entity, C context, Transition transition) {
    }
}

class ExpeditedProcessingStep<T, C> implements Step<T, C> {
    @Override
    void execute(T entity, C context, Transition transition) {
    }
}

class FinalizeActivationStep<T, C> implements Step<T, C> {
    @Override
    void execute(T entity, C context, Transition transition) {
    }
}

class HighPriorityStep<T, C> implements Step<T, C> {
    @Override
    void execute(T entity, C context, Transition transition) {
    }
}

class LockResourcesStep<T, C> implements Step<T, C> {
    @Override
    void execute(T entity, C context, Transition transition) {
    }
}

class ManagementNotificationStep<T, C> implements Step<T, C> {
    @Override
    void execute(T entity, C context, Transition transition) {
    }
}

class MediumPriorityStep<T, C> implements Step<T, C> {
    @Override
    void execute(T entity, C context, Transition transition) {
    }
}

class NotifyPaymentIssueStep<T, C> implements Step<T, C> {
    @Override
    void execute(T entity, C context, Transition transition) {
    }
}

class PremiumNotificationStep<T, C> implements Step<T, C> {
    @Override
    void execute(T entity, C context, Transition transition) {
    }
}

class PriorityProcessingStep<T, C> implements Step<T, C> {
    @Override
    void execute(T entity, C context, Transition transition) {
    }
}

class ReleaseNextEntryStep<T, C> implements Step<T, C> {
    @Override
    void execute(T entity, C context, Transition transition) {
    }
}

class SendWelcomeEmailStep<T, C> implements Step<T, C> {
    @Override
    void execute(T entity, C context, Transition transition) {
    }
}

class StandardNotificationStep<T, C> implements Step<T, C> {
    @Override
    void execute(T entity, C context, Transition transition) {
    }
}

class StandardProcessingStep<T, C> implements Step<T, C> {
    @Override
    void execute(T entity, C context, Transition transition) {
    }
}

class UrgentNotificationStep<T, C> implements Step<T, C> {
    @Override
    void execute(T entity, C context, Transition transition) {
    }
}

class UrgentProcessingStep<T, C> implements Step<T, C> {
    @Override
    void execute(T entity, C context, Transition transition) {
    }
}

class VipProcessingStep<T, C> implements Step<T, C> {
    @Override
    void execute(T entity, C context, Transition transition) {
    }
}
