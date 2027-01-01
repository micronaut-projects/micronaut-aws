/*
 * Copyright 2017-2022 original authors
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
package io.micronaut.function.aws;

import com.amazonaws.services.lambda.runtime.ClientContext;
import com.amazonaws.services.lambda.runtime.CognitoIdentity;
import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.LambdaLogger;
import io.micronaut.context.BeanContext;
import io.micronaut.context.RuntimeBeanDefinition;
import io.micronaut.context.exceptions.DisabledBeanException;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.qualifiers.PrimaryQualifier;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import jakarta.inject.Singleton;

import java.util.Collection;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Registers a bean of type {@link Context}, which resolves to the Lambda Context of the current invocation.
 * If the Lambda Context contains non-null {@link LambdaLogger}, {@link ClientContext} and {@link CognitoIdentity} they are registered as well.
 * @author Sergio del Amo
 * @since 3.2.2
 */
@Singleton
public class DefaultLambdaContextFactory implements LambdaContextFactory {

    private final InvocationBean<Context> lambdaContext;
    private final InvocationBean<LambdaLogger> lambdaLogger;
    private final InvocationBean<ClientContext> clientContext;
    private final InvocationBean<CognitoIdentity> cognitoIdentity;

    /**
     *
     * @param beanContext Bean Context.
     */
    public DefaultLambdaContextFactory(BeanContext beanContext) {
        this.lambdaContext = new InvocationBean<>(beanContext, Context.class);
        this.lambdaLogger = new InvocationBean<>(beanContext, LambdaLogger.class);
        this.clientContext = new InvocationBean<>(beanContext, ClientContext.class);
        this.cognitoIdentity = new InvocationBean<>(beanContext, CognitoIdentity.class);
    }

    @Override
    public void registerSingletons(@NonNull Context context) {
        lambdaContext.update(context);
        lambdaLogger.update(context.getLogger());
        clientContext.update(context.getClientContext());
        cognitoIdentity.update(context.getIdentity());
    }

    /**
     * A bean whose instance changes with each invocation. {@link BeanContext#registerSingleton(Class, Object)} adds a
     * bean definition every time it is called, which makes each invocation slower than the previous one. Hence, a
     * single bean definition is registered, which supplies the instance of the current invocation.
     *
     * @param <T> The bean type
     */
    private static final class InvocationBean<T> {
        private final BeanContext beanContext;
        private final Class<T> type;
        private final AtomicReference<@Nullable T> instance = new AtomicReference<>();
        private boolean registered;
        private boolean declaredByApplication;

        InvocationBean(BeanContext beanContext, Class<T> type) {
            this.beanContext = beanContext;
            this.type = type;
        }

        synchronized void update(@Nullable T newInstance) {
            T previousInstance = instance.getAndSet(newInstance);
            if (newInstance == null) {
                if (previousInstance != null && declaredByApplication) {
                    // restore the bean declared by the application
                    beanContext.destroyBean(previousInstance);
                }
                return;
            }
            if (!registered) {
                registered = true;
                register();
            }
            if (declaredByApplication) {
                // a second bean definition would make the bean ambiguous, replace the instance of the existing one
                beanContext.registerSingleton(type, newInstance);
            }
        }

        private T supply() {
            T currentInstance = instance.get();
            if (currentInstance == null) {
                // never supply the instance of a previous invocation, the lookup fails with a NoSuchBeanException
                throw new DisabledBeanException("The Lambda Context of the current invocation has no " + type.getSimpleName());
            }
            return currentInstance;
        }

        private void register() {
            Collection<BeanDefinition<T>> existing = beanContext.getBeanDefinitions(type);
            declaredByApplication = existing.stream().anyMatch(definition -> !(definition instanceof RuntimeBeanDefinition<?>));
            if (declaredByApplication) {
                return;
            }
            // An instance registered programmatically is looked up before any bean definition, so remove it.
            // Qualified instances are left alone, because they are not what an unqualified lookup returns.
            beanContext.getActiveBeanRegistrations(type).stream()
                .filter(registration -> registration.getBeanDefinition().getDeclaredQualifier() == null)
                .toList()
                .forEach(beanContext::destroyBean);
            // not a singleton, so that the supplier is called for each lookup
            RuntimeBeanDefinition.Builder<T> builder = RuntimeBeanDefinition.builder(type, this::supply);
            if (!existing.isEmpty() && existing.stream().noneMatch(BeanDefinition::isPrimary)) {
                // take precedence over the bean definitions registered programmatically
                builder.qualifier(PrimaryQualifier.instance());
            }
            beanContext.registerBeanDefinition(builder.build());
        }
    }
}
