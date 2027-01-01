package io.micronaut.function.aws.proxy.payload2;

import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPResponse;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.core.util.StringUtils;
import io.micronaut.function.aws.proxy.utils.MockContext;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Filter;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.filter.HttpServerFilter;
import io.micronaut.http.filter.ServerFilterChain;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Publisher;

import java.net.URI;
import java.util.Map;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Filters that change the mutable view of a request, or the request itself.
 */
class APIGatewayV2HTTPEventRequestChangesTest {

    private static final String SPEC_NAME = "APIGatewayV2HTTPEventRequestChangesTest";
    private static final String VIEW = "X-View";
    private static final String FILTER_PARAMETERS = "X-Filter-Parameters";

    @Test
    void aChangeOfTheMutableViewDoesNotChangeTheRequestAFilterContinuesWith() {
        APIGatewayV2HTTPResponse response = handle(event("/changes/original", "q=original", MediaType.TEXT_PLAIN, "original body"));
        assertEquals(200, response.getStatusCode());
        // the route sees the request, not the view the filter changed
        assertEquals("/changes/original|original|original body", response.getBody());
        // and the view had the changes
        assertEquals("/changes/elsewhere|changed,added|changed body", response.getHeaders().get(VIEW));
    }

    @Test
    void theFormFieldsAreNoLongerParametersOnceAFilterChangesTheContentTypeOfTheForm() {
        APIGatewayV2HTTPResponse response = handle(event("/changes/parameters", "q=query", MediaType.APPLICATION_FORM_URLENCODED, "a=1&b=2"));
        assertEquals(200, response.getStatusCode());
        // the filter read the parameters of the form request
        assertEquals("[a, b, q]", response.getHeaders().get(FILTER_PARAMETERS));
        // the route of the text request has only the query parameters, with the one the filter added
        assertEquals("[added, q]|value", response.getBody());
    }

    @Test
    void aViewOfAViewHasTheParametersAddedToTheFirstView() {
        APIGatewayV2HTTPResponse response = handle(event("/changes/twice", "q=query", MediaType.TEXT_PLAIN, "body"));
        assertEquals(200, response.getStatusCode());
        // the second view has the parameter added to the first one, and its own
        assertEquals("first,second", response.getHeaders().get(VIEW));
        // the route sees the second view the filter continued with
        assertEquals("query|first,second", response.getBody());
    }

    @Test
    void theBodyOfARequestAFilterContinuedWithAViewOfIsTheBodyBoundForTheRoute() {
        // without a Content-Length header, and with a header only changed in the view
        APIGatewayV2HTTPResponse response = handle(event("/changes/header", "q=value", MediaType.TEXT_PLAIN, "hello"));
        assertEquals(200, response.getStatusCode());
        assertEquals("1|hello|hello", response.getBody());
    }

    @Test
    void theFormOfARequestAFilterContinuedWithAViewOfHasNoQueryParameters() {
        APIGatewayV2HTTPResponse response = handle(event("/changes/header/form", "q=value", MediaType.APPLICATION_FORM_URLENCODED, "x=hello"));
        assertEquals(200, response.getStatusCode());
        assertEquals("1|{x=hello}|{x=hello}", response.getBody());
    }

    @Test
    void theBodyBoundForTheRouteDoesNotReplaceTheBodyAFilterSetInAView() {
        APIGatewayV2HTTPEvent event = event("/changes/body", "q=value", MediaType.TEXT_PLAIN, "hello");
        event.setHeaders(Map.of(HttpHeaders.CONTENT_TYPE, MediaType.TEXT_PLAIN, HttpHeaders.CONTENT_LENGTH, "5"));
        APIGatewayV2HTTPResponse response = handle(event);
        assertEquals(200, response.getStatusCode());
        // the route is bound with the body of the view
        assertEquals("changed|changed", response.getBody());
        // and the request the view was made of keeps its own
        assertEquals("hello", response.getHeaders().get(VIEW));
    }

    @Test
    void aParameterAFilterAddsToAGetRequestIsSeenByTheRoute() {
        APIGatewayV2HTTPEvent event = event("/changes/get", "q=query", MediaType.TEXT_PLAIN, null);
        event.getRequestContext().getHttp().setMethod("GET");
        APIGatewayV2HTTPResponse response = handle(event);
        assertEquals(200, response.getStatusCode());
        // the parameters of the request are kept, so the parameter of the filter is there for the route
        assertEquals("query|value", response.getBody());
    }

    private static APIGatewayV2HTTPEvent event(String path, String query, String contentType, String body) {
        APIGatewayV2HTTPEvent event = new APIGatewayV2HTTPEvent();
        event.setVersion("2.0");
        event.setRouteKey("$default");
        event.setRawPath(path);
        event.setRawQueryString(query);
        int equals = query.indexOf('=');
        event.setQueryStringParameters(Map.of(query.substring(0, equals), query.substring(equals + 1)));
        event.setHeaders(Map.of(HttpHeaders.CONTENT_TYPE, contentType));
        event.setBody(body);
        APIGatewayV2HTTPEvent.RequestContext.Http http = new APIGatewayV2HTTPEvent.RequestContext.Http();
        http.setMethod("POST");
        http.setPath(path);
        http.setProtocol("HTTP/1.1");
        http.setSourceIp("192.0.2.1");
        APIGatewayV2HTTPEvent.RequestContext context = new APIGatewayV2HTTPEvent.RequestContext();
        context.setHttp(http);
        event.setRequestContext(context);
        return event;
    }

    private static APIGatewayV2HTTPResponse handle(APIGatewayV2HTTPEvent event) {
        Map<String, Object> config = Map.of("micronaut.security.enabled", StringUtils.FALSE, "spec.name", SPEC_NAME);
        try (APIGatewayV2HTTPEventFunction handler = new APIGatewayV2HTTPEventFunction(ApplicationContext.builder().properties(config).build())) {
            return handler.handleRequest(event, new MockContext());
        }
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @Filter("/changes/original")
    static class MutateFilter implements HttpServerFilter {
        @Override
        public Publisher<MutableHttpResponse<?>> doFilter(HttpRequest<?> request, ServerFilterChain chain) {
            MutableHttpRequest<?> view = request.mutate();
            view.uri(URI.create("/changes/elsewhere?q=changed"));
            view.getParameters().add("q", "added");
            view.body("changed body");
            String changes = view.getPath() + "|" + String.join(",", view.getParameters().getAll("q")) + "|" + view.getBody(String.class).orElse(null);
            // continues with the request, not with the view
            return Publishers.map(chain.proceed(request), response -> response.header(VIEW, changes));
        }
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @Filter("/changes/parameters")
    static class ContentTypeFilter implements HttpServerFilter {
        @Override
        public Publisher<MutableHttpResponse<?>> doFilter(HttpRequest<?> request, ServerFilterChain chain) {
            String names = new TreeSet<>(request.getParameters().names()).toString();
            ((MutableHttpRequest<?>) request).getParameters().add("added", "value");
            ((MutableHttpRequest<?>) request).getHeaders().set(HttpHeaders.CONTENT_TYPE, MediaType.TEXT_PLAIN);
            return Publishers.map(chain.proceed(request), response -> response.header(FILTER_PARAMETERS, names));
        }
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @Filter("/changes/get")
    static class AddParameterFilter implements HttpServerFilter {
        @Override
        public Publisher<MutableHttpResponse<?>> doFilter(HttpRequest<?> request, ServerFilterChain chain) {
            ((MutableHttpRequest<?>) request).getParameters().add("added", "value");
            return chain.proceed(request);
        }
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @Filter("/changes/twice")
    static class MutateTwiceFilter implements HttpServerFilter {
        @Override
        public Publisher<MutableHttpResponse<?>> doFilter(HttpRequest<?> request, ServerFilterChain chain) {
            MutableHttpRequest<?> first = request.mutate();
            first.getParameters().add("added", "first");
            MutableHttpRequest<?> second = first.mutate();
            second.getParameters().add("added", "second");
            String added = String.join(",", second.getParameters().getAll("added"));
            return Publishers.map(chain.proceed(second), response -> response.header(VIEW, added));
        }
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @Filter("/changes/header/**")
    static class HeaderFilter implements HttpServerFilter {
        @Override
        public Publisher<MutableHttpResponse<?>> doFilter(HttpRequest<?> request, ServerFilterChain chain) {
            return chain.proceed(request.mutate().header("X-Example", "1"));
        }
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @Filter("/changes/body")
    static class BodyFilter implements HttpServerFilter {
        @Override
        public Publisher<MutableHttpResponse<?>> doFilter(HttpRequest<?> request, ServerFilterChain chain) {
            return Publishers.map(chain.proceed(request.mutate().body("changed")),
                response -> response.header(VIEW, request.getBody(String.class).orElse("none")));
        }
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @Controller("/changes")
    static class ChangesController {

        @Post(value = "/original", consumes = MediaType.ALL)
        String original(HttpRequest<String> request) {
            return request.getPath() + "|" + request.getParameters().get("q") + "|" + request.getBody(String.class).orElse(null);
        }

        @Post(value = "/parameters", consumes = MediaType.ALL)
        String parameters(HttpRequest<?> request) {
            return new TreeSet<>(request.getParameters().names()) + "|" + request.getParameters().get("added");
        }

        @Get("/get")
        String get(HttpRequest<?> request) {
            return request.getParameters().get("q") + "|" + request.getParameters().get("added");
        }

        @Post(value = "/twice", consumes = MediaType.ALL)
        String twice(HttpRequest<?> request) {
            return request.getParameters().get("q") + "|" + String.join(",", request.getParameters().getAll("added"));
        }

        @Post(value = "/header", consumes = MediaType.TEXT_PLAIN)
        String header(@Body String body, HttpRequest<?> request) {
            return request.getHeaders().get("X-Example") + "|" + body + "|" + request.getBody(String.class).orElse(null);
        }

        @Post(value = "/header/form", consumes = MediaType.APPLICATION_FORM_URLENCODED)
        String headerForm(@Body Map<String, Object> body, HttpRequest<?> request) {
            return request.getHeaders().get("X-Example") + "|" + body + "|" + request.getBody().orElse(null);
        }

        @Post(value = "/body", consumes = MediaType.ALL)
        String body(@Body String body, HttpRequest<?> request) {
            return body + "|" + request.getBody(String.class).orElse(null);
        }
    }
}
