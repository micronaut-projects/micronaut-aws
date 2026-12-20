package io.micronaut.function.aws.proxy;

import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyResponseEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPResponse;
import com.amazonaws.services.lambda.runtime.events.ApplicationLoadBalancerResponseEvent;
import io.micronaut.core.convert.ConversionContext;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.type.Argument;
import io.micronaut.function.aws.proxy.alb.ApplicationLoadBalancerResponseEventAdapter;
import io.micronaut.http.MutableHttpResponse;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The body of the response of an event, as the client of a test reads it.
 */
class ResponseEventAdapterBodyTest {

    private static final String TEXT = "body text";
    private static final String ENCODED = Base64.getEncoder().encodeToString(TEXT.getBytes(StandardCharsets.UTF_8));

    @Test
    void aBase64EncodedBodyOfAV2ResponseIsReadAsItsText() {
        APIGatewayV2HTTPResponse event = new APIGatewayV2HTTPResponse();
        event.setHeaders(new HashMap<>());
        event.setBody(ENCODED);
        event.setIsBase64Encoded(true);
        assertBody(new io.micronaut.function.aws.proxy.payload2.ApiGatewayProxyResponseEventAdapter<>(event, ConversionService.SHARED));

        APIGatewayV2HTTPResponse text = new APIGatewayV2HTTPResponse();
        text.setHeaders(new HashMap<>());
        text.setBody(TEXT);
        assertTextBody(new io.micronaut.function.aws.proxy.payload2.ApiGatewayProxyResponseEventAdapter<>(text, ConversionService.SHARED));
    }

    @Test
    void aBase64EncodedBodyOfAV1ResponseIsReadAsItsText() {
        APIGatewayProxyResponseEvent event = new APIGatewayProxyResponseEvent()
            .withHeaders(new HashMap<>())
            .withBody(ENCODED)
            .withIsBase64Encoded(true);
        assertBody(new io.micronaut.function.aws.proxy.payload1.ApiGatewayProxyResponseEventAdapter<>(event, ConversionService.SHARED));

        APIGatewayProxyResponseEvent text = new APIGatewayProxyResponseEvent()
            .withHeaders(new HashMap<>())
            .withBody(TEXT)
            .withIsBase64Encoded(false);
        assertTextBody(new io.micronaut.function.aws.proxy.payload1.ApiGatewayProxyResponseEventAdapter<>(text, ConversionService.SHARED));
    }

    @Test
    void aBase64EncodedBodyOfALoadBalancerResponseIsReadAsItsText() {
        ApplicationLoadBalancerResponseEvent event = new ApplicationLoadBalancerResponseEvent();
        event.setHeaders(new HashMap<>());
        event.setBody(ENCODED);
        event.setIsBase64Encoded(true);
        assertBody(new ApplicationLoadBalancerResponseEventAdapter<>(event, ConversionService.SHARED));

        ApplicationLoadBalancerResponseEvent text = new ApplicationLoadBalancerResponseEvent();
        text.setHeaders(new HashMap<>());
        text.setBody(TEXT);
        text.setIsBase64Encoded(false);
        assertTextBody(new ApplicationLoadBalancerResponseEventAdapter<>(text, ConversionService.SHARED));
    }

    private static void assertBody(MutableHttpResponse<?> response) {
        // the text, rather than the elements of the bytes
        assertEquals(Optional.of(TEXT), response.getBody(ConversionContext.of(Argument.STRING)));
        assertArrayEquals(TEXT.getBytes(StandardCharsets.UTF_8), response.getBody(ConversionContext.of(Argument.of(byte[].class))).orElseThrow());
    }

    private static void assertTextBody(MutableHttpResponse<?> response) {
        assertEquals(Optional.of(TEXT), response.getBody(ConversionContext.of(Argument.STRING)));
        assertTrue(response.getBody(ConversionContext.of(Argument.of(CharSequence.class))).isPresent());
    }
}
