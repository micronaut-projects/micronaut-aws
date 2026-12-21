package io.micronaut.function.aws.proxy;

import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPEvent;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.execution.ExecutionFlow;
import io.micronaut.core.io.buffer.ReadBuffer;
import io.micronaut.function.aws.proxy.payload2.APIGatewayV2HTTPEventServletRequest;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.body.AvailableByteBody;
import io.micronaut.http.body.ByteBody;
import io.micronaut.http.body.CloseableAvailableByteBody;
import io.micronaut.http.body.CloseableByteBody;
import io.micronaut.http.body.InternalByteBody;
import io.micronaut.http.body.stream.BodySizeLimits;
import io.micronaut.http.exceptions.ContentLengthExceededException;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.http.form.FormCapableHttpRequest;
import io.micronaut.http.form.MultipartReader;
import io.micronaut.http.multipart.RawFormField;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
    void theParametersOfAnotherFormContentTypeHaveTheFieldsWithAHashInTheirValue() {
        // the content type of a form that a subclass adds, see ApiGatewayServletRequest#isFormSubmission
        APIGatewayV2HTTPEventServletRequest<Object> request = request(MediaType.TEXT_PLAIN, "color=#blue&size=large");

        MapListOfStringAndMapStringMutableHttpParameters parameters = request.getParametersFromBody(Map.of());

        assertEquals("#blue", parameters.get("color"));
        assertEquals("large", parameters.get("size"));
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
        // like the fields, the parameters are held to the buffer limit for each field, not for the whole form
        assertEquals("v".repeat(100), request.getParameters().get("field63"));
    }

    @Test
    void theParametersOfAFormAreTheFieldsTheFormBindersRead() {
        for (String charset : new String[]{"UTF-8", "ISO-2022-JP"}) {
            String form = "a=1&b=%41+%2B&a=2&c=\u3046&&d&e=x;y#z&a=" + URLEncoder.encode("\u3048", Charset.forName(charset));
            APIGatewayV2HTTPEventServletRequest<Object> request = request(MediaType.APPLICATION_FORM_URLENCODED + "; charset=" + charset, form);
            Map<String, List<String>> fields = new LinkedHashMap<>();
            Flux.from(request.getRawFormFields()).toIterable().forEach(field -> {
                try (field) {
                    fields.computeIfAbsent(field.metadata().name(), name -> new ArrayList<>())
                        .add(((AvailableByteBody) field.byteBody()).toString(Charset.forName(charset)));
                }
            });
            Map<String, List<String>> parameters = new LinkedHashMap<>();
            request.getParameters().forEach(parameters::put);

            assertEquals(Map.of("a", List.of("1", "2", "\u3048"), "b", List.of("A +"), "c", List.of("\u3046"), "d", List.of(""), "e", List.of("x;y#z")), fields, charset);
            assertEquals(fields, parameters, charset);
            assertEquals(List.copyOf(fields.keySet()), List.copyOf(request.getParameters().names()), charset);
        }
    }

    @Test
    void theParametersOfAMultipartFormAreItsPartsThatAreNotFiles() {
        String file = "Content-Disposition: form-data; name=\"upload\"; filename=\"a.txt\"\r\nContent-Type: text/plain\r\n\r\nx=1&admin=true";
        APIGatewayV2HTTPEventServletRequest<Object> request = request(MULTIPART,
            new String(ApiGatewayFormDecoderTest.multipart(ApiGatewayFormDecoderTest.part("a", "1&b=2"), file, ApiGatewayFormDecoderTest.part("a", "3")), StandardCharsets.UTF_8));

        assertEquals(List.of("1&b=2", "3"), request.getParameters().getAll("a"));
        assertEquals(Set.of("a"), request.getParameters().names());
    }

    @Test
    void aFormWithMoreFieldsThanTheLimitIsRefusedForItsParametersAsForItsFields() {
        APIGatewayV2HTTPEventServletRequest<Object> request = request("a=1&b=2&c=3");
        request.setMultipartLimits(new MultipartReader.Limits(2, -1, -1, -1));

        assertThrows(ContentLengthExceededException.class, () -> request.getParameters().get("a"));
        assertThrows(ContentLengthExceededException.class, () -> Flux.from(request.getRawFormFields()).map(ApiGatewayServletRequestFormTest::text).collectList().block());

        APIGatewayV2HTTPEventServletRequest<Object> withinLimit = request("a=1&b=2");
        withinLimit.setMultipartLimits(new MultipartReader.Limits(2, -1, -1, -1));
        assertEquals("2", withinLimit.getParameters().get("b"));
    }

    @Test
    void aFieldLargerThanTheBufferLimitIsRefusedForTheParametersAsForTheFields() {
        APIGatewayV2HTTPEventServletRequest<Object> request = request("a=1&b=" + "v".repeat(20));
        request.setBodySizeLimits(new BodySizeLimits(Long.MAX_VALUE, 10));

        assertThrows(ContentLengthExceededException.class, () -> request.getParameters().get("a"));
        assertThrows(ContentLengthExceededException.class, () -> Flux.from(request.getRawFormFields()).map(ApiGatewayServletRequestFormTest::text).collectList().block());
    }

    @Test
    void aFormLargerThanTheRequestSizeLimitIsRefusedForTheParametersAsForTheFields() {
        APIGatewayV2HTTPEventServletRequest<Object> request = request("a=1&b=2&c=3&d=4&e=5&f=6");
        request.setBodySizeLimits(new BodySizeLimits(10, 10));

        assertThrows(ContentLengthExceededException.class, () -> request.getParameters().get("a"));
        assertThrows(ContentLengthExceededException.class, () -> Flux.from(request.getRawFormFields()).map(ApiGatewayServletRequestFormTest::text).collectList().block());
    }

    @Test
    void aMalformedEscapeIsABadRequestForTheParametersAsForTheFields() {
        APIGatewayV2HTTPEventServletRequest<Object> request = request("a=1&b=%zz");

        for (int i = 0; i < 2; i++) {
            // each time, rather than parameters without the fields of the form
            HttpStatusException e = assertThrows(HttpStatusException.class, () -> request.getParameters().get("a"));
            assertEquals(HttpStatus.BAD_REQUEST, e.getStatus());
            assertEquals("Malformed form body", e.getMessage());
        }
        HttpStatusException e = assertThrows(HttpStatusException.class, () -> Flux.from(request.getRawFormFields()).map(ApiGatewayServletRequestFormTest::text).collectList().block());
        assertEquals(HttpStatus.BAD_REQUEST, e.getStatus());
        assertEquals("Malformed form body", e.getMessage());
    }

    @Test
    void eachFieldOfAFormInAStatefulCharsetIsDecodedOnceItsAmpersandIsRead() {
        Charset charset = Charset.forName("ISO-2022-JP");
        APIGatewayV2HTTPEventServletRequest<Object> request = request(MediaType.APPLICATION_FORM_URLENCODED + "; charset=" + charset.name(), "");
        Sinks.Many<ReadBuffer> bytes = Sinks.many().unicast().onBackpressureBuffer();
        ByteBody body = request.byteBodyFactory().adapt(bytes.asFlux());
        List<String> fields = new CopyOnWriteArrayList<>();
        AtomicBoolean complete = new AtomicBoolean();
        Flux.from(request.getRawFormFields(body))
            .doOnComplete(() -> complete.set(true))
            .subscribe(field -> {
                try (field) {
                    fields.add(field.metadata().name() + "=" + ((AvailableByteBody) field.byteBody()).toString(charset));
                }
            });

        // the character is encoded with a 0x26 byte, which is not a '&' there
        bytes.tryEmitNext(request.byteBodyFactory().readBufferFactory().copyOf("first=\u3046&sec", charset));
        assertEquals(List.of("first=\u3046"), fields);
        assertFalse(complete.get());
        bytes.tryEmitNext(request.byteBodyFactory().readBufferFactory().copyOf("ond=2", charset));
        assertEquals(List.of("first=\u3046"), fields);
        bytes.tryEmitComplete();
        assertEquals(List.of("first=\u3046", "second=2"), fields);
        assertTrue(complete.get());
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

    @Test
    void aMultipartFormWithoutAValidBoundaryReleasesTheBytesItIsGivenToReadFieldsFrom() {
        List<BiFunction<FormCapableHttpRequest<?>, ByteBody, Publisher<RawFormField>>> overloads = List.of(
            FormCapableHttpRequest::getRawFormFields,
            FormCapableHttpRequest::getEncodedFormFields
        );
        for (BiFunction<FormCapableHttpRequest<?>, ByteBody, Publisher<RawFormField>> overload : overloads) {
            APIGatewayV2HTTPEventServletRequest<Object> request = request(MediaType.MULTIPART_FORM_DATA, "");
            AtomicBoolean closed = new AtomicBoolean();
            CloseableByteBody body = (CloseableByteBody) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{CloseableByteBody.class}, (proxy, method, args) -> {
                if (method.getName().equals("close")) {
                    closed.set(true);
                    return null;
                }
                throw new UnsupportedOperationException(method.getName());
            });

            Publisher<RawFormField> fields = overload.apply(request, body);

            // released before the fields are read, since no publisher reads the bytes
            assertTrue(closed.get());
            HttpStatusException e = assertThrows(HttpStatusException.class, () -> Flux.from(fields).blockLast());
            assertEquals(HttpStatus.BAD_REQUEST, e.getStatus());

            // bytes that cannot be closed themselves are claimed and released
            AtomicBoolean movedClosed = new AtomicBoolean();
            CloseableByteBody moved = (CloseableByteBody) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{CloseableByteBody.class}, (proxy, method, args) -> {
                if (method.getName().equals("close")) {
                    movedClosed.set(true);
                    return null;
                }
                throw new UnsupportedOperationException(method.getName());
            });
            Publisher<RawFormField> otherFields = overload.apply(request, new MoveOnlyByteBody(moved));

            assertTrue(movedClosed.get());
            assertThrows(HttpStatusException.class, () -> Flux.from(otherFields).blockLast());
        }
    }

    @Test
    void theParametersOfAFormAreDecodedAgainOnceItsCharsetChangesWithTheParametersAdded() {
        APIGatewayV2HTTPEventServletRequest<Object> request = request(MediaType.APPLICATION_FORM_URLENCODED + "; charset=ISO-8859-1", "a=caf%E9");
        assertEquals("caf\u00e9", request.getParameters().get("a"));
        request.getParameters().add("q", "added");

        request.getHeaders().set(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_FORM_URLENCODED + "; charset=UTF-8");

        // the escape is not a character in UTF-8, so it is replaced
        assertEquals("caf\ufffd", request.getParameters().get("a"));
        assertEquals("added", request.getParameters().get("q"));
    }

    @Test
    void theParametersOfAViewHaveTheFieldsTheRequestDecodedWithTheirOwnQuery() {
        AtomicInteger bodyReads = new AtomicInteger();
        APIGatewayV2HTTPEvent event = new APIGatewayV2HTTPEvent() {
            @Override
            public String getBody() {
                bodyReads.incrementAndGet();
                return super.getBody();
            }
        };
        event.setHeaders(new HashMap<>(Map.of(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_FORM_URLENCODED + "; charset=ISO-8859-1")));
        event.setBody("a=caf%E9");
        event.setRequestContext(APIGatewayV2HTTPEvent.RequestContext.builder()
            .withHttp(APIGatewayV2HTTPEvent.RequestContext.Http.builder().withMethod("POST").withPath("/form").build())
            .build());
        APIGatewayV2HTTPEventServletRequest<Object> request = new APIGatewayV2HTTPEventServletRequest<>(event, null, ConversionService.SHARED, null);
        assertEquals("caf\u00e9", request.getParameters().get("a"));
        int reads = bodyReads.get();

        MutableHttpRequest<Object> view = request.mutate();
        view.uri(URI.create("/form?q=1"));
        view.getParameters().add("added", "2");

        // the fields the request decoded, not decoded again
        assertEquals("caf\u00e9", view.getParameters().get("a"));
        assertEquals(reads, bodyReads.get());
        // with the query of the view only
        assertEquals("1", view.getParameters().get("q"));
        assertNull(request.getParameters().get("q"));
        assertNull(request.getParameters().get("added"));

        // decoded again in another charset
        request.getHeaders().set(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_FORM_URLENCODED + "; charset=UTF-8");
        assertEquals("caf\ufffd", view.getParameters().get("a"));
        assertEquals("2", view.getParameters().get("added"));
        assertTrue(bodyReads.get() > reads);
    }

    /**
     * Bytes that cannot be closed themselves, only claimed.
     */
    private static final class MoveOnlyByteBody extends InternalByteBody {

        private final CloseableByteBody moved;

        private MoveOnlyByteBody(CloseableByteBody moved) {
            this.moved = moved;
        }

        @Override
        public CloseableByteBody move() {
            return moved;
        }

        @Override
        public ExecutionFlow<? extends CloseableAvailableByteBody> bufferFlow() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Publisher<ReadBuffer> toReadBufferPublisher() {
            throw new UnsupportedOperationException();
        }

        @Override
        public CloseableByteBody split(SplitBackpressureMode backpressureMode) {
            throw new UnsupportedOperationException();
        }

        @Override
        public OptionalLong expectedLength() {
            throw new UnsupportedOperationException();
        }

        @Override
        public InputStream toInputStream() {
            throw new UnsupportedOperationException();
        }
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
