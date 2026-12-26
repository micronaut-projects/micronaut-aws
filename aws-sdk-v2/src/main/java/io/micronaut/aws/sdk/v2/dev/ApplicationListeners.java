/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.aws.sdk.v2.dev;

import io.micronaut.context.BeanContext;
import io.micronaut.context.BeanDefinitionsProvider;
import io.micronaut.context.BeanDependencyGraph;
import io.micronaut.context.ConfigurableBeanContext;
import io.micronaut.context.DefaultBeanDefinitionsProvider;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.event.BeanCreatedEventListener;
import io.micronaut.context.event.BeanInitializedEventListener;
import io.micronaut.context.reload.ClassChangeEvent;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.type.Argument;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.BeanDefinitionReference;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * The listeners of the application that customize beans as the context creates or initializes them. What such a
 * listener gives a bean, an execution interceptor or a retry strategy added to a client builder for instance, is not
 * injected, so the context does not see it as it decides what a restart retains: a retained client would keep running
 * it after the restart replaced its class, and keep the retired generation reachable. A bean made from a bean such a
 * listener applies to is therefore not retained, whatever the listener did, rather than the objects the SDK built
 * from it being read.
 *
 * <p>Read once, as the context stops for a restart. A client the next context adopts is not built again, so a listener
 * that applies to its builder in the next context but did not in the stopping one would never run on it. The
 * listeners the stopping context finds count, their conditions evaluated against the configuration of the restart, as
 * do those of the bean definitions of the application that the next generation's classloader loads, whose conditions
 * may hold: the ones the restart adds or changes, and the unchanged ones that the stopping context disabled, whose
 * condition on a bean, for instance, another class of the restart may meet. Only generated definitions are read, not
 * the signatures of other classes.</p>
 *
 * @author graemerocher
 * @since 5.2.0
 */
@Internal
final class ApplicationListeners {

    private static final List<Class<?>> LISTENER_TYPES = List.of(BeanCreatedEventListener.class, BeanInitializedEventListener.class);

    /**
     * The members of {@link Requires} whose result the stopping context settles, holding the configuration of the
     * restart: the others, on beans, classes, resources or a condition of the application, may hold in the next
     * generation, which adds or changes them, and not in the stopping one.
     */
    private static final Set<String> SETTLED_REQUIREMENTS = Set.of(
        "env", "notEnv", "property", "value", "notEquals", "pattern", "defaultValue", "missingProperty", "os", "notOs",
        "sdk", "version"
    );

    private final BeanContext beanContext;
    private final List<Listener> listeners;

    /**
     * @param beanContext The context
     * @param isApplicationClass Whether a class is of the application, which the restart replaces
     */
    ApplicationListeners(BeanContext beanContext, Predicate<Class<?>> isApplicationClass) {
        this(beanContext, isApplicationClass, null);
    }

    /**
     * @param beanContext The context
     * @param isApplicationClass Whether a class is of the application, which the restart replaces
     * @param change The change behind the restart, whose classloader loads the listeners of the next generation, or null
     */
    ApplicationListeners(BeanContext beanContext, Predicate<Class<?>> isApplicationClass, @Nullable ClassChangeEvent change) {
        this.beanContext = beanContext;
        List<Listener> found = new ArrayList<>();
        for (Class<?> listenerType : LISTENER_TYPES) {
            for (BeanDefinition<?> definition : beanContext.getBeanDefinitions(listenerType)) {
                Class<?> type = definition.getBeanType();
                // a listener a factory of the application produces, a lambda for instance, is typed by the interface:
                // its definition, and the factory that declares it, are of the application
                if (isApplicationClass.test(type)
                    || isApplicationClass.test(definition.getClass())
                    || definition.getDeclaringType().filter(isApplicationClass).isPresent()) {
                    found.add(new Listener(type, listened(definition, listenerType)));
                }
            }
        }
        if (change != null) {
            nextGeneration(beanContext, isApplicationClass, change, found);
        }
        this.listeners = List.copyOf(found);
    }

    /**
     * Adds the listeners that the bean definitions of the application define in the next generation, whether or not the
     * change reaches them: the stopping context keeps no definition of a listener it disabled, whose condition the next
     * one may meet. A definition that cannot be loaded, such as one referring to a class that is absent, defines no bean
     * the next context would create, nor does one whose conditions, on the configuration of the restart that the
     * stopping context holds, do not hold.
     */
    private static void nextGeneration(BeanContext beanContext, Predicate<Class<?>> isApplicationClass, ClassChangeEvent change, List<Listener> found) {
        for (BeanDefinitionReference<?> reference : references(beanContext, change.newLoader())) {
            if (!isApplicationClass.test(reference.getClass())) {
                continue;
            }
            try {
                Class<?> beanType = reference.getBeanType();
                for (Class<?> listenerType : LISTENER_TYPES) {
                    if (listenerType.isAssignableFrom(beanType)) {
                        BeanDefinition<?> definition = reference.load(beanContext);
                        if (enabled(beanContext, definition)) {
                            found.add(new Listener(beanType, listened(definition, listenerType)));
                        }
                    }
                }
            } catch (LinkageError | RuntimeException e) {
                // not a definition the next context would load
            }
        }
    }

    /**
     * The definitions a context finds with a classloader, as the next context, configured like this one, will.
     */
    private static List<BeanDefinitionReference<?>> references(BeanContext beanContext, ClassLoader classLoader) {
        BeanDefinitionsProvider provider = beanContext instanceof ConfigurableBeanContext configurable
            ? configurable.getContextConfiguration().getBeanDefinitionsProvider()
            : new DefaultBeanDefinitionsProvider();
        return provider.provide(classLoader);
    }

    /**
     * Whether the conditions of a definition of the next generation may hold. The stopping context settles only those
     * on its configuration: a definition with another condition, or one that cannot be evaluated, counts as enabled,
     * so that the client is made again rather than kept.
     */
    private static boolean enabled(BeanContext beanContext, BeanDefinition<?> definition) {
        try {
            for (AnnotationValue<Requires> requirement : definition.getAnnotationMetadata().getAnnotationValuesByType(Requires.class)) {
                for (CharSequence member : requirement.getValues().keySet()) {
                    if (!SETTLED_REQUIREMENTS.contains(member.toString())) {
                        return true;
                    }
                }
            }
            return definition.isEnabled(beanContext);
        } catch (RuntimeException | LinkageError e) {
            return true;
        }
    }

    /**
     * The type a listener listens to, from the type arguments its definition gives the listener type: any bean when
     * they are unknown.
     */
    private static Class<?> listened(BeanDefinition<?> definition, Class<?> listenerType) {
        List<Argument<?>> arguments = definition.getTypeArguments(listenerType);
        return arguments.isEmpty() ? Object.class : arguments.get(0).getType();
    }

    /**
     * The first listener of the application that applies to the bean of a definition, or to a bean it was made from:
     * one it received, or one of those received, as the dependency graph of the context records them, or else the
     * arguments it was created with.
     *
     * @param definition The definition
     * @return What the listener applies to, for the log, or null when none does
     */
    @Nullable String customizing(BeanDefinition<?> definition) {
        if (listeners.isEmpty()) {
            return null;
        }
        for (Class<?> type : madeFrom(definition)) {
            for (Listener listener : listeners) {
                if (listener.listened().isAssignableFrom(type)) {
                    return "the listener " + listener.type().getName() + " of the application customizes the " + type.getName() + " it is made from";
                }
            }
        }
        return null;
    }

    private Set<Class<?>> madeFrom(BeanDefinition<?> definition) {
        Set<Class<?>> types = new LinkedHashSet<>();
        types.add(definition.getBeanType());
        BeanDependencyGraph graph = beanContext instanceof ConfigurableBeanContext configurable ? configurable.findDependencyGraph().orElse(null) : null;
        if (graph != null) {
            for (BeanDefinition<?> dependency : graph.transitiveDependenciesOf(definition)) {
                types.add(dependency.getBeanType());
            }
        } else {
            for (Argument<?> argument : definition.getConstructor().getArguments()) {
                types.add(argument.getType());
            }
        }
        return types;
    }

    /**
     * A listener of the application, and the type of the beans it listens to.
     *
     * @param type The class of the listener
     * @param listened The type it listens to
     */
    private record Listener(Class<?> type, Class<?> listened) {
    }
}
