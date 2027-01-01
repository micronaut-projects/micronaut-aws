package io.micronaut.function.aws

import com.amazonaws.services.lambda.runtime.*
import io.micronaut.context.ApplicationContext
import io.micronaut.context.ApplicationContextBuilder
import io.micronaut.context.BeanProvider
import io.micronaut.context.LifeCycle
import io.micronaut.context.RuntimeBeanDefinition
import io.micronaut.context.annotation.Any
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.context.exceptions.NoSuchBeanException
import io.micronaut.core.annotation.NonNull
import io.micronaut.inject.qualifiers.PrimaryQualifier
import io.micronaut.inject.qualifiers.Qualifiers
import jakarta.inject.Inject
import jakarta.inject.Singleton
import spock.lang.Specification

class LambdaContextSpec extends Specification {

    void "Lambda Context beans are registered"() {
        given:
        ApplicationContextBuilder builder = ApplicationContext.builder()
                .properties(Collections.singletonMap(
                        "spec.name", "LambdaContextSpec"
                ))
        MicronautRequestHandler handler = new LambdaContextSpecHandler(builder)

        when:
        String result = handler.handleRequest("Foo", createContext())

        then:
        handler.applicationContext.containsBean(Context)
        handler.applicationContext.containsBean(LambdaLogger)
        handler.applicationContext.containsBean(CognitoIdentity)
        handler.applicationContext.containsBean(ClientContext)
        "XXX" == result
    }

    void "verify LambdaLogger CognitoIdentity and ClientContext are not registered if null"() {
        given:
        ApplicationContextBuilder builder = ApplicationContext.builder()
                .properties(Collections.singletonMap(
                        "spec.name", "LambdaContextSpec"
                ))
        MicronautRequestHandler handler = new LambdaContextSpecHandler(builder)

        when:
        String result = handler.handleRequest("Foo", createContextWithoutCollaborators())

        then:
        handler.applicationContext.containsBean(Context)
        and: 'LambdaLogger is not registered if Lambda Context::getLambdaLogger is null'
        !handler.applicationContext.containsBean(LambdaLogger)

        and: 'CognitoIdentity is not registered if Lambda Context::getIdentity is null"'
        !handler.applicationContext.containsBean(CognitoIdentity)

        and: 'ClientContext is not registered if Lambda Context::getClientContext is null"'
        !handler.applicationContext.containsBean(ClientContext)

        and:
        "XXX" == result
    }

    void "invoking the handler repeatedly does not add bean definitions and resolves the beans of the current invocation"() {
        given:
        MicronautRequestHandler handler = new LambdaContextSpecHandler(ApplicationContext.builder()
                .properties(Collections.singletonMap("spec.name", "LambdaContextSpec")))
        ApplicationContext applicationContext = handler.applicationContext

        when:
        String result = handler.handleRequest("Foo", createContext("first"))
        int numberOfBeanDefinitions = applicationContext.allBeanDefinitions.size()

        then:
        "first" == result

        when:
        List<String> results = (1..50).collect { handler.handleRequest("Foo", createContext("request-" + it)) }
        Context last = createContext("last")
        results << handler.handleRequest("Foo", last)

        then: 'the beans are those of the current invocation'
        results == (1..50).collect { "request-" + it } + ["last"]
        applicationContext.getBean(Context).is(last)
        applicationContext.getBean(LambdaLogger).is(last.logger)
        applicationContext.getBean(CognitoIdentity).is(last.identity)
        applicationContext.getBean(ClientContext).is(last.clientContext)

        and: 'there is a single bean definition per type'
        applicationContext.getBeanDefinitions(Context).size() == 1
        applicationContext.getBeanDefinitions(LambdaLogger).size() == 1
        applicationContext.getBeanDefinitions(CognitoIdentity).size() == 1
        applicationContext.getBeanDefinitions(ClientContext).size() == 1
        applicationContext.allBeanDefinitions.size() == numberOfBeanDefinitions

        cleanup:
        handler.close()
    }

    void "collaborators absent from the first Lambda Context are registered by a later invocation"() {
        given:
        MicronautRequestHandler handler = new LambdaContextSpecHandler(ApplicationContext.builder()
                .properties(Collections.singletonMap("spec.name", "LambdaContextSpec")))
        ApplicationContext applicationContext = handler.applicationContext

        when:
        handler.handleRequest("Foo", createContextWithoutCollaborators())

        then:
        !applicationContext.containsBean(LambdaLogger)
        !applicationContext.containsBean(CognitoIdentity)
        !applicationContext.containsBean(ClientContext)

        when:
        Context context = createContext("second")
        handler.handleRequest("Foo", context)

        then:
        applicationContext.getBean(LambdaLogger).is(context.logger)
        applicationContext.getBean(CognitoIdentity).is(context.identity)
        applicationContext.getBean(ClientContext).is(context.clientContext)

        cleanup:
        handler.close()
    }

    void "the invocation's Lambda Context is resolved if the application declares a Context bean"() {
        given:
        MicronautRequestHandler handler = new LambdaContextSpecHandler(ApplicationContext.builder()
                .properties(["spec.name": "LambdaContextSpec", "declare.context": "true"]))

        expect:
        "one" == handler.handleRequest("Foo", createContext("one"))
        "two" == handler.handleRequest("Foo", createContext("two"))
        handler.applicationContext.getBeanDefinitions(Context).size() == 1

        cleanup:
        handler.close()
    }

    void "the invocation's Lambda Context is resolved if a Context was registered programmatically"() {
        given:
        MicronautRequestHandler handler = new LambdaContextSpecHandler(ApplicationContext.builder()
                .properties(["spec.name": "LambdaContextSpec"]))
        handler.applicationContext.registerSingleton(Context, createContext("registered"))

        when:
        List<String> results = (1..50).collect { handler.handleRequest("Foo", createContext("request-" + it)) }

        then:
        results == (1..50).collect { "request-" + it }
        handler.applicationContext.getBean(Context).awsRequestId == "request-50"

        and: 'the one registered programmatically, and the one of the invocations'
        handler.applicationContext.getBeanDefinitions(Context).size() == 2

        cleanup:
        handler.close()
    }

    void "a qualified Context registered programmatically is left alone"() {
        given:
        MicronautRequestHandler handler = new LambdaContextSpecHandler(ApplicationContext.builder()
                .properties(["spec.name": "LambdaContextSpec"]))
        ClosableContext named = new ClosableContext()
        boolean lazyInstantiated = false
        handler.applicationContext.registerSingleton(Context, named, Qualifiers.byName("named"))
        handler.applicationContext.registerBeanDefinition(RuntimeBeanDefinition.builder(Context, () -> {
            lazyInstantiated = true
            new DeclaredContext()
        }).singleton(true).named("lazy").build())

        when:
        List<String> results = (1..5).collect { handler.handleRequest("Foo", createContext("request-" + it)) }

        then:
        results == (1..5).collect { "request-" + it }
        handler.applicationContext.getBean(Context, Qualifiers.byName("named")).is(named)
        !named.stopped
        !lazyInstantiated
        handler.applicationContext.getBeanDefinitions(Context).size() == 3

        cleanup:
        handler.close()
    }

    void "a primary Context registered programmatically takes precedence"() {
        given:
        MicronautRequestHandler handler = new LambdaContextSpecHandler(ApplicationContext.builder()
                .properties(["spec.name": "LambdaContextSpec"]))
        handler.applicationContext.registerSingleton(Context, new DeclaredContext(), PrimaryQualifier.instance())

        expect:
        (1..5).collect { handler.handleRequest("Foo", createContext("request-" + it)) } == ["declared"] * 5
        handler.applicationContext.getBeanDefinitions(Context).size() == 2

        cleanup:
        handler.close()
    }

    static class ClosableContext extends DeclaredContext implements LifeCycle<ClosableContext> {
        boolean stopped

        @Override
        boolean isRunning() {
            !stopped
        }

        @Override
        ClosableContext stop() {
            stopped = true
            this
        }
    }

    void "#type.simpleName of a previous invocation is not resolved if the current invocation has none"() {
        given:
        MicronautRequestHandler handler = new LambdaContextSpecHandler(ApplicationContext.builder()
                .properties(["spec.name": "LambdaContextSpec"]))
        ApplicationContext applicationContext = handler.applicationContext
        Context first = createContext("first")
        Context third = createContext("third")

        when:
        handler.handleRequest("Foo", first)

        then:
        applicationContext.getBean(type).is(value(first))

        when:
        handler.handleRequest("Foo", createContextWithoutCollaborators())

        then:
        !applicationContext.findBean(type).isPresent()
        applicationContext.getBeansOfType(type).isEmpty()

        when:
        applicationContext.getBean(type)

        then:
        thrown(NoSuchBeanException)

        when:
        handler.handleRequest("Foo", third)

        then:
        applicationContext.getBean(type).is(value(third))
        applicationContext.getBeanDefinitions(type).size() == 1

        cleanup:
        handler.close()

        where:
        type            | value
        CognitoIdentity | { Context c -> c.identity }
        ClientContext   | { Context c -> c.clientContext }
        LambdaLogger    | { Context c -> c.logger }
    }

    void "the identity declared by the application is resolved if the current invocation has none"() {
        given:
        MicronautRequestHandler handler = new LambdaContextSpecHandler(ApplicationContext.builder()
                .properties(["spec.name": "LambdaContextSpec", "declare.identity": "true"]))
        Context first = createContext("first")

        when:
        handler.handleRequest("Foo", first)

        then:
        handler.applicationContext.getBean(CognitoIdentity).is(first.identity)

        when:
        handler.handleRequest("Foo", createContextWithoutCollaborators())

        then:
        handler.applicationContext.getBean(CognitoIdentity).identityId == "declared"

        cleanup:
        handler.close()
    }

    @Requires(property = "declare.identity", value = "true")
    @Factory
    static class DeclaredIdentityFactory {
        @Singleton
        CognitoIdentity identity() {
            new DeclaredIdentity()
        }
    }

    static class DeclaredIdentity implements CognitoIdentity {
        final String identityId = "declared"
        final String identityPoolId = null
    }

    @Requires(property = "declare.context", value = "true")
    @Factory
    static class DeclaredContextFactory {
        @Singleton
        Context context() {
            new DeclaredContext()
        }
    }

    static class DeclaredContext implements Context {
        final String awsRequestId = "declared"
        final String logGroupName = null
        final String logStreamName = null
        final String functionName = null
        final String functionVersion = null
        final String invokedFunctionArn = null
        final CognitoIdentity identity = null
        final ClientContext clientContext = null
        final int remainingTimeInMillis = 0
        final int memoryLimitInMB = 0
        final LambdaLogger logger = null
    }

    static interface RequestIdProvider {
        @NonNull
        Optional<String> requestId();
    }

    @Requires(property = "spec.name", value = "LambdaContextSpec")
    @Singleton
    static class DefaultRequestIdProvider implements RequestIdProvider {

        private final BeanProvider<Context> context

        DefaultRequestIdProvider(@Any BeanProvider<Context> context) {
            this.context = context
        }

        @Override
        @NonNull
        Optional<String> requestId() {
            context.isPresent() ? Optional.of(context.get().awsRequestId) : Optional.empty()
        }
    }

    static class LambdaContextSpecHandler extends MicronautRequestHandler<String, String> {
        @Inject
        RequestIdProvider requestIdProvider
        LambdaContextSpecHandler(ApplicationContextBuilder builder) {
            super(builder)
        }

        @Override
        String execute(String input) {
            requestIdProvider.requestId().orElse(null)
        }
    }

    Context createContextWithoutCollaborators() {
        Stub(Context) {
            getAwsRequestId() >> 'XXX'
            getIdentity() >> null
            getClientContext() >> null
            getClientContext() >> null
            getLogger() >> null
        }
    }

    Context createContext(String requestId = 'XXX') {
        CognitoIdentity identity = Mock(CognitoIdentity)
        ClientContext clientContext = Mock(ClientContext)
        LambdaLogger logger = Mock(LambdaLogger)
        Stub(Context) {
            getAwsRequestId() >> requestId
            getIdentity() >> identity
            getClientContext() >> clientContext
            getLogger() >> logger
        }
    }
}
