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

package org.transflux.yaml;

import org.transflux.core.action.ActionDef;
import org.transflux.core.action.Compensation;
import org.transflux.yaml.ConditionDescriptors.Target;
import org.transflux.yaml.ListenerEntries.Category;
import org.transflux.yaml.ListenerEntries.Hook;
import org.transflux.yaml.TypeArguments.Expected;
import org.yaml.snakeyaml.nodes.Node;

import java.util.List;

/**
 * The keys every action declaration accepts around its own content, whatever its form:
 * compensation and its routes, a loop, and listeners.
 */
final class ActionKeys {

    private final Classes classes;
    private final Class<?> entityType;
    private final ListenerEntries listeners;
    private final ConditionDescriptors conditions;

    ActionKeys(Classes classes, Class<?> entityType, ListenerEntries listeners, ConditionDescriptors conditions) {
        this.classes = classes;
        this.entityType = entityType;
        this.listeners = listeners;
        this.conditions = conditions;
    }

    /**
     * Applies the shared keys of an action declaration to its def.
     *
     * @param map the declaration
     * @param def the action's def, inside its configurer
     * @param runsAgainst the context the action runs against - its registration's, or the enclosing
     *                    list's for a declaration in place; {@code null} for a registration naming none
     *
     * @throws DefinitionLoadException when a key is not valid
     */
    void apply(NodeMap map, ActionDef<Object, Object, ?> def, Class<?> runsAgainst) {
        // A registration naming no context runs against Object, as the untyped Java registration does.
        Class<?> context = runsAgainst == null ? Object.class : runsAgainst;
        if (map.optionalNode("compensation") != null) {
            Compensation<Object, Object> compensation = compensation(map, context);
            map.at(map.requiredNode("compensation"), () -> def.withCompensation(compensation));
        }

        List<Node> routes = map.optionalList("compensationRoutes");
        if (routes != null) {
            for (int i = 0; i < routes.size(); i++) {
                route(map, routes.get(i), i + 1, def, context);
            }
        }

        loop(map, def, context);

        listeners.hooks(map, context, List.of(
            new Hook("onStart", Category.ACTION, def::onStart, (id, cfg) -> def.onStart(id, cfg::accept)),
            new Hook("onComplete", Category.ACTION, def::onComplete, (id, cfg) -> def.onComplete(id, cfg::accept)),
            new Hook("onError", Category.ACTION, def::onError, (id, cfg) -> def.onError(id, cfg::accept))));
    }

    private void loop(NodeMap map, ActionDef<Object, Object, ?> def, Class<?> context) {
        Node condition = map.optionalNode("while");
        Integer limit = map.optionalInt("maxIterations");
        if (condition != null) {
            // Under its key, so a fault in the condition names the loop it belongs to.
            conditions.descriptor(map.within("while"), condition, context, Target.of(
                def::repeatWhile, def::repeatWhileExpression, def::repeatWhile,
                def::repeatWhile, def::repeatWhile, def::repeatWhile));
        } else if (limit != null) {
            // Refused here rather than at build, so the document's line is reported.
            throw map.error(map.requiredNode("maxIterations"), "'maxIterations' guards a loop; it needs 'while' beside it");
        }
        if (limit != null) {
            map.at(map.requiredNode("maxIterations"), () -> def.maxIterations(limit));
        }
    }

    private void route(NodeMap owner, Node node, int position, ActionDef<Object, Object, ?> def, Class<?> context) {
        NodeMap entry = NodeMap.of(owner.document(), node, owner.declarationPath(), "a compensationRoutes entry");
        Class<? extends Throwable> exception =
            classes.requiredClass(entry, "exception", Throwable.class).asSubclass(Throwable.class);
        // The position names the route, since a second route on one exception is what the def call refuses.
        NodeMap route = entry.within("route " + position + " (" + exception.getName() + ")");
        Compensation<Object, Object> compensation = compensation(route, context);
        route.at(route.requiredNode("exception"), () -> def.forException(exception, compensation));
        route.rejectUnknownKeys();
    }

    private Compensation<Object, Object> compensation(NodeMap map, Class<?> context) {
        return TypeArguments.overObjects(classes.instantiate(map, "compensation", Compensation.class,
            Expected.superOf(entityType), Expected.superOf(context)));
    }
}
