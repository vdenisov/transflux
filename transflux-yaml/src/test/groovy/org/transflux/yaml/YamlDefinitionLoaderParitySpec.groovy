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

package org.transflux.yaml

import org.transflux.core.StateMachine
import org.transflux.core.transition.ProcessResult
import org.transflux.core.transition.TransitionResult
import org.transflux.yaml.ParityMachine.Account
import org.transflux.yaml.ParityMachine.Activation
import spock.lang.Specification

/**
 * Drives one state machine written in each DSL - {@link ParityMachine} and the corpus document
 * declaring it again - through the same scenarios, and requires the two to agree on every result,
 * on the machine's id and version, and on what every listener saw.
 */
class YamlDefinitionLoaderParitySpec extends Specification {

    /** One delivery per listener and hook the machine declares, as the listeners record them. */
    static final List<String> LISTENED = [
        'state:ENTRY:active',
        'state:ENTRY:closed',
        'exit:draft:activate',
        'exit:suspended:reactivate',
        'transition:START:activate:manual-activate',
        'transition:COMPLETE:activate:manual-activate',
        'transition:START:terminate:null',
        'transition:ERROR:terminate:null',
        'transition:REJECTED:terminate:null',
        'action:START:charge:STEP',
        'action:COMPLETE:notification-flow:OPERATION',
        'action:ERROR:explode:STEP',
        'explode-error:IllegalStateException',
        'explode-error:IllegalArgumentException']

    def 'the Java and the YAML definition behave alike'() {
        when:
        Map<String, Object> java = drive(ParityMachine.definition().build())
        Map<String, Object> yaml = drive(LoaderFixtures.loadResource('parity/parity-machine.transflux.yml', Account)
            .build())

        then:
        yaml == java

        and: 'the scenarios reached what the machine declares, so two equally broken machines cannot agree'
        java.outcomes[0].executed == ['prepare', 'charge', 'charge', 'notification-flow', 'notification-flow/render',
                                      'notification-flow/render/render-body', 'notification-flow/tier',
                                      'notification-flow/tier/premium-notice']
        java.outcomes[0].chargeId == 'charge-for-p7'
        java.outcomes[0..2]*.executed*.last() == ['notification-flow/tier/premium-notice',
                                                  'notification-flow/tier/standard-notice',
                                                  'notification-flow/tier/basic-notice']
        java.outcomes[3..7]*.transition == [null, 'suspend', 'reactivate', 'suspend', 'close']
        java.outcomes[5].executed == ['prepare', 'attempt', 'attempt']
        java.outcomes[8..10]*.compensated == [['reserve'], ['reserve'], ['reserve']]
        java.outcomes[11].transition == 'reactivate'
        java.outcomes[11].success
        java.outcomes[12] == [success: false, source: 'active', target: 'closed', transition: 'terminate',
                              executed: [], compensated: [], error: 'TransfluxConditionException']
        java.inline.findAll { it in ['route-undo', 'release', 'argument-undo'] } ==
            ['route-undo', 'release', 'argument-undo']
        java.async.findAll { it.startsWith('audit:') } == ['audit:e', 'audit:p1', 'audit:p4', 'audit:p7']

        and: 'every listener category delivered'
        java.inline.containsAll(LISTENED)

        and: 'the rejection notified its own hook alone: start and error for terminate come from the three failures'
        java.inline.count('transition:START:terminate:null') == 3
        java.inline.count('transition:ERROR:terminate:null') == 3
        java.inline.count('transition:REJECTED:terminate:null') == 1
    }

    /**
     * Runs every scenario against a machine and closes it, which waits for its async actions.
     *
     * @param sm the machine
     *
     * @return what each scenario returned, the machine's id and version, and what the listeners
     *         and components recorded: in order on the driving thread, sorted from the executor
     */
    private static Map<String, Object> drive(StateMachine<Account> sm) {
        ParityMachine.INLINE.clear()
        ParityMachine.ASYNC.clear()
        ParityMachine.driver = Thread.currentThread()
        List<Map<String, Object>> outcomes = []
        Map<String, Object> metadata
        try {
            // The shared manual trigger, taking each branch of the choice.
            [7, 4, 1].each { priority ->
                Activation context = new Activation("p${priority}")
                outcomes << describe(sm.entity(new Account(priority, null)).fire('manual-activate', context)) +
                    [chargeId: context.chargeId]
            }

            // The event filter refuses, then passes; the shared trigger fires from the other state;
            // the data gate holds.
            Account account = new Account(5, null)
            sm.entity(account).fire('manual-activate', new Activation('e'))
            outcomes << describe(sm.entity(account).processEvent('OVERDUE', 'EARLY'))
            outcomes << describe(sm.entity(account).processEvent('OVERDUE', 'LATE'))
            outcomes << describe(sm.entity(account).fire('manual-activate', new Activation('again')))
            outcomes << describe(sm.entity(account).processEvent('OVERDUE', 'LATE'))
            account.priority = -1
            outcomes << describe(sm.entity(account).processDataChange())

            // A route, the fallback no route answers for, and a second route.
            ['boom', 'other', 'arg'].each { failure ->
                Account failing = new Account(1, failure)
                failing.state = 'active'
                outcomes << describe(sm.entity(failing).transitionTo('closed'))
            }

            // An event trigger building its typed transition's context from the event.
            Account resumed = new Account(5, null)
            resumed.state = 'suspended'
            outcomes << describe(sm.entity(resumed).processEvent('RESUMED', 'back'))

            // A pre-condition refusing, which the rejected hook observes.
            Account frozen = new Account(1, 'frozen')
            frozen.state = 'active'
            outcomes << describe(sm.entity(frozen).transitionTo('closed'))

            metadata = [id: sm.id, version: sm.version]
        } finally {
            sm.close()
        }
        return [outcomes: outcomes, metadata: metadata, inline: ParityMachine.INLINE.toList(),
                async: ParityMachine.ASYNC.toList().sort()]
    }

    private static Map<String, Object> describe(TransitionResult<Account> result) {
        return [success    : result.success,
                source     : result.sourceStateId,
                target     : result.targetStateId,
                transition : result.transitionId,
                executed   : result.executedPath*.toString(),
                compensated: result.compensatedPath*.toString(),
                error      : result.error?.class?.simpleName]
    }

    private static Map<String, Object> describe(ProcessResult<Account> result) {
        return [fired: result.fired(), trigger: result.firedTriggerId()] +
            (result.result().map { describe(it) }.orElse([:]) as Map<String, Object>)
    }
}
