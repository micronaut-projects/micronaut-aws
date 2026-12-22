package io.micronaut.function.aws.proxy.security

import com.amazonaws.serverless.proxy.internal.testutils.AwsProxyRequestBuilder
import com.amazonaws.serverless.proxy.internal.testutils.MockLambdaContext
import com.amazonaws.services.lambda.runtime.Context
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.function.aws.proxy.MicronautLambdaContainerHandler
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Produces
import io.micronaut.http.MediaType
import io.micronaut.security.annotation.Secured
import io.micronaut.security.rules.SecurityRule
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.security.Principal

import static io.micronaut.http.HttpMethod.GET

class MicronautLambdaAuthenticationFetcherSpec extends Specification {

    @Shared @AutoCleanup MicronautLambdaContainerHandler handler = new MicronautLambdaContainerHandler(
            ApplicationContext.builder('spec.name': 'MicronautLambdaAuthenticationFetcherSpec')
    )

    @Shared @AutoCleanup MicronautLambdaContainerHandler trustingHandler = new MicronautLambdaContainerHandler(
            ApplicationContext.builder(
                    'spec.name': 'MicronautLambdaAuthenticationFetcherSpec',
                    (MicronautLambdaAuthenticationFetcher.TRUST_ALB_OIDC_IDENTITY_HEADER): true
            )
    )

    @Shared Context lambdaContext = new MockLambdaContext()

    void "an API Gateway request with only the x-amzn-oidc-identity header is not authenticated"() {
        given:
        def request = new AwsProxyRequestBuilder('/whoami', GET.toString())
                .header(MicronautLambdaAuthenticationFetcher.HEADER_OIDC_IDENTITY, 'admin')
                .build()

        expect:
        handler.proxy(request, lambdaContext).statusCode == 401
        trustingHandler.proxy(request, lambdaContext).statusCode == 401
    }

    void "an Application Load Balancer request's x-amzn-oidc-identity header is ignored by default"() {
        given:
        def request = new AwsProxyRequestBuilder('/whoami', GET.toString())
                .alb()
                .header(MicronautLambdaAuthenticationFetcher.HEADER_OIDC_IDENTITY, 'admin')
                .build()

        expect:
        handler.proxy(request, lambdaContext).statusCode == 401
    }

    void "an Application Load Balancer request is authenticated with the header when trusted"() {
        given:
        def request = new AwsProxyRequestBuilder('/whoami', GET.toString())
                .alb()
                .header(MicronautLambdaAuthenticationFetcher.HEADER_OIDC_IDENTITY, 'alice')
                .build()

        when:
        def response = trustingHandler.proxy(request, lambdaContext)

        then:
        response.statusCode == 200
        response.body == 'alice'
    }

    void "an API Gateway request is authenticated with its authorizer"() {
        given:
        def request = new AwsProxyRequestBuilder('/whoami', GET.toString())
                .authorizerPrincipal('bob')
                .build()

        when:
        def response = handler.proxy(request, lambdaContext)

        then:
        response.statusCode == 200
        response.body == 'bob'
    }

    @Requires(property = 'spec.name', value = 'MicronautLambdaAuthenticationFetcherSpec')
    @Controller('/whoami')
    @Secured(SecurityRule.IS_AUTHENTICATED)
    static class WhoAmIController {
        @Get
        @Produces(MediaType.TEXT_PLAIN)
        String index(Principal principal) {
            principal.name
        }
    }
}
