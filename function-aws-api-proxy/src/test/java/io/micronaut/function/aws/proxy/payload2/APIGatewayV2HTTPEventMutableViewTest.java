package io.micronaut.function.aws.proxy.payload2;

import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPResponse;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.function.aws.proxy.utils.MockContext;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Filter;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.filter.HttpServerFilter;
import io.micronaut.http.filter.ServerFilterChain;
import io.micronaut.http.filter.ServerFilterPhase;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.rules.SecurityRule;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Publisher;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A route a filter continued with a mutable view of the request to: the event Lambda received is the one of the
 * request, e.g. for the claims of its authorizer.
 */
class APIGatewayV2HTTPEventMutableViewTest {

    private static final String SPEC_NAME = "APIGatewayV2HTTPEventMutableViewTest";
    private static final String OIDC_IDENTITY = "x-amzn-oidc-identity";

    @Test
    void theClaimsOfTheAuthorizerOfTheEventAuthenticateAViewRatherThanAHeader() {
        APIGatewayV2HTTPEvent event = event("/view/secured", Map.of(OIDC_IDENTITY, "bob"));
        APIGatewayV2HTTPEvent.RequestContext.Authorizer.JWT jwt = new APIGatewayV2HTTPEvent.RequestContext.Authorizer.JWT();
        jwt.setClaims(Map.of("sub", "alice"));
        APIGatewayV2HTTPEvent.RequestContext.Authorizer authorizer = new APIGatewayV2HTTPEvent.RequestContext.Authorizer();
        authorizer.setJwt(jwt);
        event.getRequestContext().setAuthorizer(authorizer);

        APIGatewayV2HTTPResponse response = handle(event);

        assertEquals(200, response.getStatusCode());
        assertEquals("alice", response.getBody());
    }

    @Test
    void theHeaderAuthenticatesAViewOfAnEventWithoutClaims() {
        APIGatewayV2HTTPResponse response = handle(event("/view/secured", Map.of(OIDC_IDENTITY, "bob")));

        assertEquals(200, response.getStatusCode());
        assertEquals("bob", response.getBody());
    }

    @Test
    void theEventIsBoundForAView() {
        APIGatewayV2HTTPResponse response = handle(event("/view/event", Map.of()));

        assertEquals(200, response.getStatusCode());
        assertEquals("/view/event", response.getBody());
    }

    private static APIGatewayV2HTTPEvent event(String path, Map<String, String> headers) {
        APIGatewayV2HTTPEvent event = new APIGatewayV2HTTPEvent();
        event.setVersion("2.0");
        event.setRouteKey("$default");
        event.setRawPath(path);
        event.setHeaders(new HashMap<>(headers));
        APIGatewayV2HTTPEvent.RequestContext.Http http = new APIGatewayV2HTTPEvent.RequestContext.Http();
        http.setMethod("GET");
        http.setPath(path);
        http.setProtocol("HTTP/1.1");
        APIGatewayV2HTTPEvent.RequestContext context = new APIGatewayV2HTTPEvent.RequestContext();
        context.setHttp(http);
        event.setRequestContext(context);
        return event;
    }

    private static APIGatewayV2HTTPResponse handle(APIGatewayV2HTTPEvent event) {
        Map<String, Object> config = Map.of("spec.name", SPEC_NAME);
        try (APIGatewayV2HTTPEventFunction handler = new APIGatewayV2HTTPEventFunction(ApplicationContext.builder().properties(config).build())) {
            return handler.handleRequest(event, new MockContext());
        }
    }

    /**
     * Continues with a mutable view of the request, before the security filter.
     */
    @Requires(property = "spec.name", value = SPEC_NAME)
    @Filter("/view/**")
    static class MutateFilter implements HttpServerFilter {
        @Override
        public Publisher<MutableHttpResponse<?>> doFilter(HttpRequest<?> request, ServerFilterChain chain) {
            return chain.proceed(request.mutate());
        }

        @Override
        public int getOrder() {
            return ServerFilterPhase.FIRST.order();
        }
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @Controller("/view")
    static class ViewController {

        @Secured(SecurityRule.IS_AUTHENTICATED)
        @Get(value = "/secured", produces = MediaType.TEXT_PLAIN)
        String secured(Authentication authentication) {
            return authentication.getName();
        }

        @Secured(SecurityRule.IS_ANONYMOUS)
        @Get(value = "/event", produces = MediaType.TEXT_PLAIN)
        String event(APIGatewayV2HTTPEvent event) {
            return event.getRawPath();
        }
    }
}
