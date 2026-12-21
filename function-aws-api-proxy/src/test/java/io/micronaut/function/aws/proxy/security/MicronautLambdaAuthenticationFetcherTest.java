package io.micronaut.function.aws.proxy.security;

import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyResponseEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPResponse;
import com.amazonaws.services.lambda.runtime.events.ApplicationLoadBalancerRequestEvent;
import com.amazonaws.services.lambda.runtime.events.ApplicationLoadBalancerResponseEvent;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.function.aws.proxy.alb.ApplicationLoadBalancerFunction;
import io.micronaut.function.aws.proxy.payload1.ApiGatewayProxyRequestEventFunction;
import io.micronaut.function.aws.proxy.payload2.APIGatewayV2HTTPEventFunction;
import io.micronaut.function.aws.proxy.utils.MockContext;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.rules.SecurityRule;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Which requests {@link MicronautLambdaAuthenticationFetcher} authenticates with the {@code x-amzn-oidc-identity}
 * header: API Gateway passes a client's header through, so only an Application Load Balancer request, and only
 * when enabled.
 */
class MicronautLambdaAuthenticationFetcherTest {

    private static final String SPEC_NAME = "MicronautLambdaAuthenticationFetcherTest";
    private static final String PATH = "/fetcher/secured";
    private static final String OIDC_IDENTITY = "x-amzn-oidc-identity";
    private static final Map<String, String> SPOOFED = Map.of(OIDC_IDENTITY, "admin");

    @Test
    void theHeaderDoesNotAuthenticateAPayloadV1Event() {
        assertEquals(401, handle(v1Event(SPOOFED, null), false).getStatusCode());
    }

    @Test
    void theHeaderDoesNotAuthenticateAPayloadV1EventEvenIfTheLoadBalancerHeaderIsTrusted() {
        assertEquals(401, handle(v1Event(SPOOFED, null), true).getStatusCode());
    }

    @Test
    void theHeaderDoesNotAuthenticateAPayloadV1EventWithAnAuthorizerWithoutClaims() {
        assertEquals(401, handle(v1Event(SPOOFED, new HashMap<>(Map.of("principalId", "x"))), true).getStatusCode());
    }

    @Test
    void theClaimsOfTheAuthorizerAuthenticateAPayloadV1EventRatherThanTheHeader() {
        APIGatewayProxyResponseEvent response = handle(v1Event(SPOOFED, new HashMap<>(Map.of("claims", Map.of("sub", "alice")))), true);

        assertEquals(200, response.getStatusCode());
        assertEquals("alice", response.getBody());
    }

    @Test
    void theHeaderDoesNotAuthenticateAPayloadV2Event() {
        assertEquals(401, handle(v2Event(SPOOFED, null), false).getStatusCode());
    }

    @Test
    void theHeaderDoesNotAuthenticateAPayloadV2EventEvenIfTheLoadBalancerHeaderIsTrusted() {
        assertEquals(401, handle(v2Event(SPOOFED, null), true).getStatusCode());
    }

    @Test
    void theClaimsOfTheAuthorizerAuthenticateAPayloadV2EventRatherThanTheHeader() {
        APIGatewayV2HTTPResponse response = handle(v2Event(SPOOFED, Map.of("sub", "alice")), true);

        assertEquals(200, response.getStatusCode());
        assertEquals("alice", response.getBody());
    }

    @Test
    void theHeaderDoesNotAuthenticateALoadBalancerEventByDefault() {
        assertEquals(401, handle(albEvent(SPOOFED), false).getStatusCode());
    }

    @Test
    void theHeaderAuthenticatesALoadBalancerEventIfTrusted() {
        ApplicationLoadBalancerResponseEvent response = handle(albEvent(Map.of(OIDC_IDENTITY, "bob")), true);

        assertEquals(200, response.getStatusCode());
        assertEquals("bob", response.getBody());
    }

    @Test
    void aLoadBalancerEventWithoutTheHeaderIsNotAuthenticated() {
        assertEquals(401, handle(albEvent(Map.of()), true).getStatusCode());
    }

    private static APIGatewayProxyRequestEvent v1Event(Map<String, String> headers, Map<String, Object> authorizer) {
        APIGatewayProxyRequestEvent event = new APIGatewayProxyRequestEvent();
        event.setPath(PATH);
        event.setHttpMethod("GET");
        event.setHeaders(new HashMap<>(headers));
        APIGatewayProxyRequestEvent.ProxyRequestContext context = new APIGatewayProxyRequestEvent.ProxyRequestContext();
        context.setAuthorizer(authorizer);
        event.setRequestContext(context);
        return event;
    }

    private static APIGatewayV2HTTPEvent v2Event(Map<String, String> headers, Map<String, String> claims) {
        APIGatewayV2HTTPEvent event = new APIGatewayV2HTTPEvent();
        event.setVersion("2.0");
        event.setRouteKey("$default");
        event.setRawPath(PATH);
        event.setHeaders(new HashMap<>(headers));
        APIGatewayV2HTTPEvent.RequestContext.Http http = new APIGatewayV2HTTPEvent.RequestContext.Http();
        http.setMethod("GET");
        http.setPath(PATH);
        http.setProtocol("HTTP/1.1");
        APIGatewayV2HTTPEvent.RequestContext context = new APIGatewayV2HTTPEvent.RequestContext();
        context.setHttp(http);
        if (claims != null) {
            APIGatewayV2HTTPEvent.RequestContext.Authorizer.JWT jwt = new APIGatewayV2HTTPEvent.RequestContext.Authorizer.JWT();
            jwt.setClaims(claims);
            APIGatewayV2HTTPEvent.RequestContext.Authorizer authorizer = new APIGatewayV2HTTPEvent.RequestContext.Authorizer();
            authorizer.setJwt(jwt);
            context.setAuthorizer(authorizer);
        }
        event.setRequestContext(context);
        return event;
    }

    private static ApplicationLoadBalancerRequestEvent albEvent(Map<String, String> headers) {
        ApplicationLoadBalancerRequestEvent event = new ApplicationLoadBalancerRequestEvent();
        event.setPath(PATH);
        event.setHttpMethod("GET");
        event.setHeaders(new HashMap<>(headers));
        return event;
    }

    private static ApplicationContext context(boolean trustAlbHeader) {
        return ApplicationContext.builder()
            .properties(Map.of(
                "spec.name", SPEC_NAME,
                MicronautLambdaAuthenticationFetcher.TRUST_ALB_OIDC_IDENTITY_HEADER, trustAlbHeader
            ))
            .build();
    }

    private static APIGatewayProxyResponseEvent handle(APIGatewayProxyRequestEvent event, boolean trustAlbHeader) {
        try (ApiGatewayProxyRequestEventFunction handler = new ApiGatewayProxyRequestEventFunction(context(trustAlbHeader))) {
            return handler.handleRequest(event, new MockContext());
        }
    }

    private static APIGatewayV2HTTPResponse handle(APIGatewayV2HTTPEvent event, boolean trustAlbHeader) {
        try (APIGatewayV2HTTPEventFunction handler = new APIGatewayV2HTTPEventFunction(context(trustAlbHeader))) {
            return handler.handleRequest(event, new MockContext());
        }
    }

    private static ApplicationLoadBalancerResponseEvent handle(ApplicationLoadBalancerRequestEvent event, boolean trustAlbHeader) {
        try (ApplicationLoadBalancerFunction handler = new ApplicationLoadBalancerFunction(context(trustAlbHeader))) {
            return handler.handleRequest(event, new MockContext());
        }
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @Controller("/fetcher")
    static class SecuredController {

        @Secured(SecurityRule.IS_AUTHENTICATED)
        @Get(value = "/secured", produces = MediaType.TEXT_PLAIN)
        String secured(Authentication authentication) {
            return authentication.getName();
        }
    }
}
