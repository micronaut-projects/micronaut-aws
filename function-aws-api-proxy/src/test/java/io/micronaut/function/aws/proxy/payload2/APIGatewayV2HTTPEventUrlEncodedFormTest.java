package io.micronaut.function.aws.proxy.payload2;

import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPResponse;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.util.StringUtils;
import io.micronaut.function.aws.proxy.utils.MockContext;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Post;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * The limits of the server for a URL-encoded form, for the fields the form binders read and for the parameters of
 * the request alike.
 */
class APIGatewayV2HTTPEventUrlEncodedFormTest {

    private static final String SPEC_NAME = "APIGatewayV2HTTPEventUrlEncodedFormTest";

    @Test
    void aFormWithAsManyFieldsAsTheLimitIsRead() {
        for (String path : new String[]{"/form/fields", "/form/parameters"}) {
            APIGatewayV2HTTPResponse response = handle(path, form(128, "v"), Map.of());
            assertEquals(200, response.getStatusCode(), path);
            assertEquals("128", response.getBody(), path);
        }
    }

    @Test
    void aFormWithMoreFieldsThanTheLimitIsRefused() {
        for (String path : new String[]{"/form/fields", "/form/parameters"}) {
            assertEquals(413, handle(path, form(129, "v"), Map.of()).getStatusCode(), path);
        }
    }

    @Test
    void aFieldLargerThanTheBufferLimitIsRefused() {
        Map<String, Object> limits = Map.of("micronaut.server.max-request-buffer-size", "1KB");
        for (String path : new String[]{"/form/fields", "/form/parameters"}) {
            assertEquals(200, handle(path, form(5, "v".repeat(100)), limits).getStatusCode(), path);
            assertEquals(413, handle(path, form(1, "v".repeat(1025)), limits).getStatusCode(), path);
        }
    }

    @Test
    void aMalformedEscapeIsABadRequestThatDoesNotTellTheBytesOfTheForm() {
        for (String path : new String[]{"/form/fields", "/form/parameters"}) {
            APIGatewayV2HTTPResponse response = handle(path, "a=1&b=%zzsecret", Map.of());
            assertEquals(400, response.getStatusCode(), path);
            assertFalse(response.getBody().contains("zz"), response.getBody());
        }
    }

    @Test
    void theParametersAreTheFieldsTheFormBindersRead() {
        APIGatewayV2HTTPResponse response = handle("/form/same", "a=%41+%2B&b=x;y#z&c", Map.of());
        assertEquals(200, response.getStatusCode());
        assertEquals("{a=A +, b=x;y#z, c=}", response.getBody());
    }

    private static String form(int fields, String value) {
        StringBuilder form = new StringBuilder();
        for (int i = 0; i < fields; i++) {
            form.append(i == 0 ? "" : "&").append("field").append(i).append('=').append(value);
        }
        return form.toString();
    }

    private static APIGatewayV2HTTPResponse handle(String path, String body, Map<String, Object> properties) {
        APIGatewayV2HTTPEvent event = new APIGatewayV2HTTPEvent();
        event.setVersion("2.0");
        event.setRouteKey("$default");
        event.setRawPath(path);
        event.setHeaders(Map.of(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_FORM_URLENCODED));
        event.setBody(body);
        APIGatewayV2HTTPEvent.RequestContext.Http http = new APIGatewayV2HTTPEvent.RequestContext.Http();
        http.setMethod("POST");
        http.setPath(path);
        http.setProtocol("HTTP/1.1");
        APIGatewayV2HTTPEvent.RequestContext context = new APIGatewayV2HTTPEvent.RequestContext();
        context.setHttp(http);
        event.setRequestContext(context);
        Map<String, Object> config = new HashMap<>(properties);
        config.put("micronaut.security.enabled", StringUtils.FALSE);
        config.put("spec.name", SPEC_NAME);
        try (APIGatewayV2HTTPEventFunction handler = new APIGatewayV2HTTPEventFunction(ApplicationContext.builder().properties(config).build())) {
            return handler.handleRequest(event, new MockContext());
        }
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @Controller("/form")
    static class FormController {

        @Post(uri = "/fields", consumes = MediaType.APPLICATION_FORM_URLENCODED, produces = MediaType.TEXT_PLAIN)
        String fields(@Body Map<String, String> form) {
            return String.valueOf(form.size());
        }

        @Post(uri = "/parameters", consumes = MediaType.APPLICATION_FORM_URLENCODED, produces = MediaType.TEXT_PLAIN)
        String parameters(HttpRequest<?> request) {
            return String.valueOf(request.getParameters().names().size());
        }

        @Post(uri = "/same", consumes = MediaType.APPLICATION_FORM_URLENCODED, produces = MediaType.TEXT_PLAIN)
        String same(HttpRequest<?> request, @Body Map<String, String> form) {
            Map<String, String> parameters = new TreeMap<>();
            request.getParameters().forEach((name, values) -> parameters.put(name, String.join(",", values)));
            return parameters.equals(new TreeMap<>(form)) ? parameters.toString() : "parameters " + parameters + " but form " + new TreeMap<>(form);
        }
    }
}
