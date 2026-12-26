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

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * The limits of the server for a multipart form.
 */
class APIGatewayV2HTTPEventMultipartTest {

    private static final String SPEC_NAME = "APIGatewayV2HTTPEventMultipartTest";
    private static final String BOUNDARY = "boundary42";

    @Test
    void aFormWithAsManyPartsAsTheLimitIsRead() {
        APIGatewayV2HTTPResponse response = handle(form(128, "v"), Map.of());
        assertEquals(200, response.getStatusCode());
        assertEquals("128", response.getBody());
    }

    @Test
    void aFormWithMorePartsThanTheLimitIsRefused() {
        APIGatewayV2HTTPResponse response = handle(form(129, "v"), Map.of());
        assertEquals(413, response.getStatusCode());
    }

    @Test
    void aPartLargerThanTheLimitsOfTheServerIsRefused() {
        Map<String, Object> limits = Map.of("micronaut.server.max-request-buffer-size", "1KB", "micronaut.server.multipart.max-file-size", "1KB");
        assertEquals(200, handle(form(1, "v".repeat(100)), limits).getStatusCode());
        assertEquals(413, handle(form(1, "v".repeat(1025)), limits).getStatusCode());
    }

    @Test
    void aPartWithHeadersLargerThanTheLimitIsRefused() {
        String body = "--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"a\"\r\nX-Long: " + "x".repeat(8192) + "\r\n\r\n1\r\n--" + BOUNDARY + "--\r\n";
        APIGatewayV2HTTPResponse response = handle(body, Map.of());
        assertEquals(413, response.getStatusCode());
    }

    @Test
    void aMalformedFormIsABadRequestThatDoesNotTellTheDetailsOfTheParser() {
        String body = "--" + BOUNDARY + "\r\nnot a header\r\n\r\n1\r\n--" + BOUNDARY + "--\r\n";
        APIGatewayV2HTTPResponse response = handle(body, Map.of());
        assertEquals(400, response.getStatusCode());
        assertFalse(response.getBody().contains("not a header"), response.getBody());
        assertFalse(response.getBody().contains("Malformed multipart header"), response.getBody());
    }

    @Test
    void aTextFieldIsReadInTheCharsetOfItsPartByTheParametersAsByTheBodyBinder() {
        byte[] value = "caf\u00e9".getBytes(StandardCharsets.ISO_8859_1);
        byte[] head = ("--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"a\"\r\nContent-Type: text/plain; charset=ISO-8859-1\r\n\r\n")
            .getBytes(StandardCharsets.UTF_8);
        byte[] tail = ("\r\n--" + BOUNDARY + "--\r\n").getBytes(StandardCharsets.UTF_8);
        byte[] body = new byte[head.length + value.length + tail.length];
        System.arraycopy(head, 0, body, 0, head.length);
        System.arraycopy(value, 0, body, head.length, value.length);
        System.arraycopy(tail, 0, body, head.length + value.length, tail.length);

        APIGatewayV2HTTPResponse response = handle("/multipart/charset", Base64.getEncoder().encodeToString(body), true, Map.of());

        assertEquals(200, response.getStatusCode());
        assertEquals("caf\u00e9|caf\u00e9", response.getBody());
    }

    @Test
    void aTextFieldInAnUnsupportedCharsetIsABadRequestForTheParameters() {
        for (String charset : new String[]{"x-no-such-charset", "not a charset!"}) {
            String body = "--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"a\"\r\nContent-Type: text/plain; charset=\"" + charset
                + "\"\r\n\r\nvalue\r\n--" + BOUNDARY + "--\r\n";

            APIGatewayV2HTTPResponse response = handle("/multipart/parameters", body, false, Map.of());

            assertEquals(400, response.getStatusCode(), charset);
        }
    }

    private static String form(int parts, String value) {
        StringBuilder form = new StringBuilder();
        for (int i = 0; i < parts; i++) {
            form.append("--").append(BOUNDARY).append("\r\nContent-Disposition: form-data; name=\"field").append(i).append("\"\r\n\r\n").append(value).append("\r\n");
        }
        return form.append("--").append(BOUNDARY).append("--\r\n").toString();
    }

    private static APIGatewayV2HTTPResponse handle(String body, Map<String, Object> properties) {
        return handle("/multipart", body, false, properties);
    }

    private static APIGatewayV2HTTPResponse handle(String path, String body, boolean base64Encoded, Map<String, Object> properties) {
        APIGatewayV2HTTPEvent event = new APIGatewayV2HTTPEvent();
        event.setVersion("2.0");
        event.setRouteKey("$default");
        event.setRawPath(path);
        event.setHeaders(Map.of(HttpHeaders.CONTENT_TYPE, MediaType.MULTIPART_FORM_DATA + "; boundary=" + BOUNDARY));
        event.setBody(body);
        event.setIsBase64Encoded(base64Encoded);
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
    @Controller("/multipart")
    static class MultipartController {

        @Post(consumes = MediaType.MULTIPART_FORM_DATA, produces = MediaType.TEXT_PLAIN)
        String fields(@Body Map<String, String> form) {
            return String.valueOf(new TreeMap<>(form).size());
        }

        @Post(value = "/charset", consumes = MediaType.MULTIPART_FORM_DATA, produces = MediaType.TEXT_PLAIN)
        String charset(HttpRequest<?> request, @Body Map<String, String> form) {
            return request.getParameters().get("a") + "|" + form.get("a");
        }

        @Post(value = "/parameters", consumes = MediaType.MULTIPART_FORM_DATA, produces = MediaType.TEXT_PLAIN)
        String parameters(HttpRequest<?> request) {
            return String.valueOf(request.getParameters().get("a"));
        }
    }
}
