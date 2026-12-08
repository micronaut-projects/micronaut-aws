package io.micronaut.function.aws.proxy;

import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPEvent;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.io.buffer.ReadBuffer;
import io.micronaut.function.aws.proxy.payload2.APIGatewayV2HTTPEventServletRequest;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.body.AvailableByteBody;
import io.micronaut.http.body.ByteBody;
import io.micronaut.http.body.CloseableByteBody;
import io.micronaut.http.body.stream.BodySizeLimits;
import io.micronaut.http.form.FormCapableHttpRequest;
import io.micronaut.http.multipart.RawFormField;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The fields of the form body of an API Gateway request.
 */
class ApiGatewayServletRequestFormTest {

    private static final String MULTIPART = MediaType.MULTIPART_FORM_DATA + "; boundary=" + ApiGatewayFormDecoderTest.BOUNDARY;

    @Test
    void eachFieldOfAUrlEncodedFormIsDecodedOnceItIsRead() {
        APIGatewayV2HTTPEventServletRequest<Object> request = request("");
        Sinks.Many<ReadBuffer> bytes = Sinks.many().unicast().onBackpressureBuffer();
        ByteBody body = request.byteBodyFactory().adapt(bytes.asFlux());
        List<String> fields = new CopyOnWriteArrayList<>();
        AtomicBoolean complete = new AtomicBoolean();
        Flux.from(request.getRawFormFields(body))
            .doOnComplete(() -> complete.set(true))
            .subscribe(field -> fields.add(text(field)));

        bytes.tryEmitNext(buffer(request, "first=1&sec"));
        // the first field is there before the rest of the form is read
        assertEquals(List.of("first=1"), fields);
        bytes.tryEmitNext(buffer(request, "ond=%32&third"));
        assertEquals(List.of("first=1", "second=2"), fields);
        bytes.tryEmitComplete();
        assertEquals(List.of("first=1", "second=2", "third="), fields);
        assertTrue(complete.get());
    }

    @Test
    void aFieldOfAFormReadAtOnceIsOnlyDecodedOnceItIsRequested() {
        // the whole form is in one buffer, as in an event
        APIGatewayV2HTTPEventServletRequest<Object> request = request("first=1&second=%zz&third=3");

        // the malformed escape of the second field is never decoded
        List<String> fields = Flux.from(request.getRawFormFields()).take(1).map(ApiGatewayServletRequestFormTest::text).collectList().block();

        assertEquals(List.of("first=1"), fields);
    }

    @Test
    void theParametersOfAFormHaveTheFieldsWithAHashOrASemicolonInTheirValue() {
        APIGatewayV2HTTPEventServletRequest<Object> request = request("color=#blue&size=large&list=a;b");

        assertEquals("#blue", request.getParameters().get("color"));
        assertEquals("large", request.getParameters().get("size"));
        assertEquals("a;b", request.getParameters().get("list"));
    }

    @Test
    void aFormOfManySmallFieldsCanBeLargerThanTheBufferLimit() {
        int limit = 1024;
        StringBuilder form = new StringBuilder();
        for (int i = 0; i < 64; i++) {
            form.append(i == 0 ? "" : "&").append("field").append(i).append('=').append("v".repeat(100));
        }
        APIGatewayV2HTTPEventServletRequest<Object> request = request(form.toString());
        request.setBodySizeLimits(new BodySizeLimits(Long.MAX_VALUE, limit));
        assertTrue(form.length() > 4 * limit);

        List<String> fields = Flux.from(request.getRawFormFields()).map(ApiGatewayServletRequestFormTest::text).collectList().block();

        assertEquals(64, fields.size());
        assertEquals("field63=" + "v".repeat(100), fields.get(63));
    }

    @Test
    void aViewWhoseBodyWasSetReleasesTheBytesItIsGivenToReadFieldsFrom() {
        List<BiFunction<FormCapableHttpRequest<?>, ByteBody, ?>> overloads = List.of(
            FormCapableHttpRequest::getRawFormFields,
            FormCapableHttpRequest::getEncodedFormFields
        );
        for (BiFunction<FormCapableHttpRequest<?>, ByteBody, ?> overload : overloads) {
            MutableHttpRequest<?> view = request("a=1").mutate();
            view.body("replaced");
            AtomicBoolean closed = new AtomicBoolean();
            CloseableByteBody body = (CloseableByteBody) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{CloseableByteBody.class}, (proxy, method, args) -> {
                if (method.getName().equals("close")) {
                    closed.set(true);
                    return null;
                }
                throw new UnsupportedOperationException(method.getName());
            });

            assertThrows(IllegalStateException.class, () -> overload.apply((FormCapableHttpRequest<?>) view, body));

            assertTrue(closed.get());
        }
    }

    @Test
    void aPartOfAMultipartFormIsReadOnceTheBoundaryThatEndsItIsRead() {
        APIGatewayV2HTTPEventServletRequest<Object> request = request(MULTIPART, "");
        Sinks.Many<ReadBuffer> bytes = Sinks.many().unicast().onBackpressureBuffer();
        ByteBody body = request.byteBodyFactory().adapt(bytes.asFlux());
        List<String> fields = new CopyOnWriteArrayList<>();
        AtomicBoolean complete = new AtomicBoolean();
        Flux.from(request.getRawFormFields(body))
            .doOnComplete(() -> complete.set(true))
            .subscribe(field -> fields.add(text(field)));

        String form = new String(ApiGatewayFormDecoderTest.multipart(ApiGatewayFormDecoderTest.part("first", "1"), ApiGatewayFormDecoderTest.part("second", "2")), StandardCharsets.UTF_8);
        int second = form.indexOf("Content-Disposition", form.indexOf("Content-Disposition") + 1);
        // the first part and the boundary after it, but not the rest of the form
        bytes.tryEmitNext(buffer(request, form.substring(0, second)));
        assertEquals(List.of("first=1"), fields);
        bytes.tryEmitNext(buffer(request, form.substring(second)));
        assertEquals(List.of("first=1", "second=2"), fields);
        assertTrue(!complete.get());
        bytes.tryEmitComplete();
        assertTrue(complete.get());
    }

    @Test
    void aPartOfAMultipartFormReadAtOnceIsOnlyReadOnceItIsRequested() {
        // the whole form is in one buffer, as in an event, and its second part is malformed
        APIGatewayV2HTTPEventServletRequest<Object> request = request(MULTIPART,
            new String(ApiGatewayFormDecoderTest.multipart(ApiGatewayFormDecoderTest.part("first", "1"), "malformed header\r\n\r\n2"), StandardCharsets.UTF_8));

        List<String> fields = Flux.from(request.getRawFormFields()).take(1).map(ApiGatewayServletRequestFormTest::text).collectList().block();

        assertEquals(List.of("first=1"), fields);
    }

    private static APIGatewayV2HTTPEventServletRequest<Object> request(String body) {
        return request(MediaType.APPLICATION_FORM_URLENCODED, body);
    }

    private static APIGatewayV2HTTPEventServletRequest<Object> request(String contentType, String body) {
        APIGatewayV2HTTPEvent event = new APIGatewayV2HTTPEvent();
        event.setHeaders(Map.of(HttpHeaders.CONTENT_TYPE, contentType));
        event.setBody(body);
        event.setRequestContext(APIGatewayV2HTTPEvent.RequestContext.builder()
            .withHttp(APIGatewayV2HTTPEvent.RequestContext.Http.builder().withMethod("POST").withPath("/form").build())
            .build());
        return new APIGatewayV2HTTPEventServletRequest<>(event, null, ConversionService.SHARED, null);
    }

    private static ReadBuffer buffer(APIGatewayV2HTTPEventServletRequest<?> request, String text) {
        return request.byteBodyFactory().readBufferFactory().copyOf(text, StandardCharsets.UTF_8);
    }

    private static String text(RawFormField field) {
        try (field) {
            String value = ((AvailableByteBody) field.byteBody()).toString(StandardCharsets.UTF_8);
            assertNull(field.metadata().fileName());
            return field.metadata().name() + "=" + value;
        }
    }
}
