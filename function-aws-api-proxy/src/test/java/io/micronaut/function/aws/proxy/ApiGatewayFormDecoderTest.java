package io.micronaut.function.aws.proxy;

import io.micronaut.core.io.buffer.ReadBuffer;
import io.micronaut.core.io.buffer.ReadBufferFactory;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.body.AvailableByteBody;
import io.micronaut.http.exceptions.ContentLengthExceededException;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.http.form.MultipartReader;
import io.micronaut.http.multipart.RawFormField;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiGatewayFormDecoderTest {

    static final String BOUNDARY = "boundary42";
    private static final MediaType CONTENT_TYPE = MediaType.of(MediaType.MULTIPART_FORM_DATA + "; boundary=" + BOUNDARY);

    @Test
    void aMalformedEscapeInAValueIsRefusedWhetherTheValueIsDecodedOrNot() {
        for (boolean encoded : new boolean[]{false, true}) {
            for (String form : new String[]{"name=%zz", "name=abc%", "name=abc%4", "ok=1&name=%G1"}) {
                HttpStatusException e = assertThrows(HttpStatusException.class, () -> decode(form, encoded), form + " " + encoded);
                assertEquals(HttpStatus.BAD_REQUEST, e.getStatus(), form + " " + encoded);
                // the details of the decoder, with the bytes of the form, are only logged
                assertEquals("Malformed form body", e.getMessage(), form + " " + encoded);
            }
        }
    }

    @Test
    void theEncodedValueIsKeptAsItAppearsInTheBody() {
        assertEquals(List.of("name=%41+b%2Bc", "empty="), decode("name=%41+b%2Bc&empty=", true));
    }

    @Test
    void theDecodedValueIsPercentDecoded() {
        assertEquals(List.of("name=A b+c", "empty="), decode("name=%41+b%2Bc&empty=", false));
    }

    @Test
    void aFormInAStatefulCharsetIsSplitAtItsCharactersNotItsBytes() {
        Charset charset = Charset.forName("ISO-2022-JP");
        byte[] bytes = "name=\u3046&other=1".getBytes(charset);
        // the character is encoded with a 0x26 byte, which is not a '&' there
        assertEquals(List.of("name=\u3046", "other=1"), decode(bytes, charset, false));
    }

    @Test
    void aFormIsSplitAtItsBytesInAMultibyteCharsetWhoseTrailBytesAreNeverAnAmpersand() {
        for (String name : new String[]{"UTF-8", "Shift_JIS", "GBK", "Big5", "EUC-JP", "windows-1252", "ISO-8859-15"}) {
            Charset charset = Charset.forName(name);
            String value = charset.newEncoder().canEncode('\u3046') ? "\u3046" : "\u00e9";
            assertEquals(List.of("name=" + value, "other=1"), decode(("name=" + value + "&other=1").getBytes(charset), charset, false), name);
        }
    }

    @Test
    void aUrlEncodedFormWithMoreFieldsThanTheLimitIsRefused() {
        ApiGatewayFormDecoder.UrlEncodedLimits limits = new ApiGatewayFormDecoder.UrlEncodedLimits(2, -1);
        for (Charset charset : new Charset[]{StandardCharsets.UTF_8, Charset.forName("ISO-2022-JP")}) {
            byte[] form = "a=1&b=2&c=3".getBytes(charset);

            assertEquals(List.of("a=1", "b=2"), decode("a=1&b=2".getBytes(charset), charset, false, limits), charset.name());
            assertThrows(ContentLengthExceededException.class, () -> decode(form, charset, false, limits), charset.name());
            assertEquals(List.of("a=1", "b=2"), ApiGatewayFormDecoder.urlEncoded(Flux.just(buffer(form, 0, form.length)), charset, false, limits)
                .take(2).map(field -> text(field, charset)).collectList().block(), charset.name());
        }
    }

    @Test
    void aUrlEncodedFieldLargerThanTheLimitIsRefusedBeforeItsEndIsRead() {
        ApiGatewayFormDecoder.UrlEncodedLimits limits = new ApiGatewayFormDecoder.UrlEncodedLimits(-1, 10);
        for (Charset charset : new Charset[]{StandardCharsets.UTF_8, Charset.forName("ISO-2022-JP")}) {
            assertEquals(List.of("a=12345678", "b=1"), decode("a=12345678&b=1".getBytes(charset), charset, false, limits), charset.name());
            assertThrows(ContentLengthExceededException.class, () -> decode("a=1&b=123456789".getBytes(charset), charset, false, limits), charset.name());

            // the field is refused once more bytes than the limit are read, before its '&' or the end of the form
            Sinks.Many<ReadBuffer> bytes = Sinks.many().unicast().onBackpressureBuffer();
            AtomicReference<Throwable> failure = new AtomicReference<>();
            ApiGatewayFormDecoder.urlEncoded(bytes.asFlux(), charset, false, limits).subscribe(RawFormField::close, failure::set);
            byte[] first = "a=123456789".getBytes(charset);
            bytes.tryEmitNext(buffer(first, 0, first.length));
            assertInstanceOf(ContentLengthExceededException.class, failure.get(), charset.name());
        }
    }

    @Test
    void eachFieldOfAFormInAStatefulCharsetIsDecodedOnceItsCharactersAreRead() {
        Charset charset = Charset.forName("ISO-2022-JP");
        // the escapes of the second field are bytes in the charset
        byte[] form = ("first=\u3046&second=" + URLEncoder.encode("\u3046\u3048", charset) + "&third=x").getBytes(charset);
        int second = indexOf(form, "second".getBytes(charset));
        Sinks.Many<ReadBuffer> bytes = Sinks.many().unicast().onBackpressureBuffer();
        List<String> fields = new CopyOnWriteArrayList<>();
        AtomicBoolean complete = new AtomicBoolean();
        ApiGatewayFormDecoder.urlEncoded(bytes.asFlux(), charset, false, ApiGatewayFormDecoder.UrlEncodedLimits.UNLIMITED)
            .doOnComplete(() -> complete.set(true))
            .subscribe(field -> fields.add(text(field, charset)));

        // the first bytes of the character of the first field, which only the next bytes end
        bytes.tryEmitNext(buffer(form, 0, 10));
        assertEquals(List.of(), fields);
        // the rest of the first field, its '&' and the start of the second
        bytes.tryEmitNext(buffer(form, 10, second + 3));
        assertEquals(List.of("first=\u3046"), fields);
        bytes.tryEmitNext(buffer(form, second + 3, form.length));
        assertEquals(List.of("first=\u3046", "second=\u3046\u3048"), fields);
        assertFalse(complete.get());
        bytes.tryEmitComplete();
        assertEquals(List.of("first=\u3046", "second=\u3046\u3048", "third=x"), fields);
        assertTrue(complete.get());
    }

    @Test
    void aFormInAStatefulCharsetIsReadInAnyBytes() {
        Charset charset = Charset.forName("ISO-2022-JP");
        byte[] form = ("a=\u3046&b=" + URLEncoder.encode("\u3046+\u3048", charset) + "&c=\u3048x\u3046&d").getBytes(charset);
        for (int size = 1; size <= form.length; size++) {
            List<ReadBuffer> buffers = new ArrayList<>();
            for (int i = 0; i < form.length; i += size) {
                buffers.add(buffer(form, i, Math.min(form.length, i + size)));
            }
            List<String> fields = ApiGatewayFormDecoder.urlEncoded(Flux.fromIterable(buffers), charset, false, ApiGatewayFormDecoder.UrlEncodedLimits.UNLIMITED)
                .map(field -> text(field, charset)).collectList().block();
            assertEquals(List.of("a=\u3046", "b=\u3046+\u3048", "c=\u3048x\u3046", "d="), fields, "buffers of " + size);
        }
    }

    @Test
    void anIncompleteCharacterAtTheEndOfAFormInAStatefulCharsetIsReplacedLikeInAString() {
        Charset charset = Charset.forName("ISO-2022-JP");
        byte[] full = "a=\u3046".getBytes(charset);
        // the escape sequence and the first byte of the character, without the second and the escape back to ASCII
        byte[] form = Arrays.copyOf(full, full.length - 4);
        String replaced = new String(form, charset);
        String expected = replaced.substring(0, 2) + new String(replaced.substring(2).getBytes(charset), charset);

        assertEquals(List.of(expected), decode(form, charset, false));
        List<ReadBuffer> buffers = new ArrayList<>();
        for (int i = 0; i < form.length; i++) {
            buffers.add(buffer(form, i, i + 1));
        }
        assertEquals(List.of(expected), ApiGatewayFormDecoder.urlEncoded(Flux.fromIterable(buffers), charset, false, ApiGatewayFormDecoder.UrlEncodedLimits.UNLIMITED)
            .map(field -> text(field, charset)).collectList().block());
    }

    @Test
    void aMultipartFormWithMorePartsThanTheLimitIsRefused() {
        byte[] form = multipart(part("a", "1"), part("b", "2"), part("c", "3"));
        MultipartReader.Limits limits = new MultipartReader.Limits(2, -1, -1, -1);

        assertThrows(ContentLengthExceededException.class, () -> multipart(form, limits).collectList().block());
        assertEquals(List.of("a=1", "b=2"), multipart(form, limits).take(2).map(ApiGatewayFormDecoderTest::text).collectList().block());
    }

    @Test
    void aPartLargerThanTheLimitIsRefused() {
        byte[] form = multipart(part("small", "1234567890"), part("large", "12345678901"));
        MultipartReader.Limits limits = new MultipartReader.Limits(-1, -1, 10, -1);

        assertThrows(ContentLengthExceededException.class, () -> multipart(form, limits).collectList().block());
    }

    @Test
    void aPartWithHeadersLargerThanTheLimitIsRefused() {
        byte[] form = multipart(part("a", "1"), "Content-Disposition: form-data; name=\"b\"\r\nX-Long: " + "x".repeat(200) + "\r\n\r\n2");
        MultipartReader.Limits limits = new MultipartReader.Limits(-1, 128, -1, -1);

        assertThrows(ContentLengthExceededException.class, () -> multipart(form, limits).collectList().block());
    }

    @Test
    void theRestOfAMultipartFormIsNotReadOnceTheFirstPartIsCancelled() {
        // the headers of the second part exceed the limit, and its third is malformed
        byte[] form = multipart(part("a", "1"), "X-Long: " + "x".repeat(200) + "\r\n\r\n2", "malformed header\r\n\r\n3");
        MultipartReader.Limits limits = new MultipartReader.Limits(-1, 128, -1, -1);

        assertEquals(List.of("a=1"), multipart(form, limits).take(1).map(ApiGatewayFormDecoderTest::text).collectList().block());
    }

    @Test
    void aMalformedMultipartFormIsABadRequestWithoutTheDetailsOfTheParser() {
        byte[] form = multipart(part("a", "1"), "malformed header\r\n\r\n2");

        HttpStatusException e = assertThrows(HttpStatusException.class, () -> multipart(form, MultipartReader.Limits.UNLIMITED).collectList().block());

        assertEquals(HttpStatus.BAD_REQUEST, e.getStatus());
        assertEquals("Malformed form body", e.getMessage());
    }

    @Test
    void aMultipartFormIsReadInAnyBytes() {
        byte[] form = multipart(part("a", "1"), part("b", "2".repeat(100)), part("c", ""));
        for (int size = 1; size <= form.length; size++) {
            List<ReadBuffer> buffers = new ArrayList<>();
            for (int i = 0; i < form.length; i += size) {
                buffers.add(ReadBufferFactory.getJdkFactory().adapt(Arrays.copyOfRange(form, i, Math.min(form.length, i + size))));
            }
            List<String> fields = ApiGatewayFormDecoder.multipart(Flux.fromIterable(buffers), CONTENT_TYPE, MultipartReader.Limits.UNLIMITED)
                .map(ApiGatewayFormDecoderTest::text).collectList().block();
            assertEquals(List.of("a=1", "b=" + "2".repeat(100), "c="), fields, "buffers of " + size);
        }
    }

    @Test
    void aFieldIsHeldToTheLimitInBytesInACharsetSplitAtItsCharacters() {
        Charset charset = StandardCharsets.UTF_16BE;
        // five characters, ten bytes
        byte[] form = "a=bcd&e=f".getBytes(charset);

        assertEquals(List.of("a=bcd", "e=f"), decode(form, charset, false, new ApiGatewayFormDecoder.UrlEncodedLimits(-1, 10)));
        assertThrows(ContentLengthExceededException.class, () -> decode(form, charset, false, new ApiGatewayFormDecoder.UrlEncodedLimits(-1, 9)));
    }

    @Test
    void theEscapeSequencesOfAStatefulCharsetCountTowardsTheLimitOfAField() {
        Charset charset = Charset.forName("ISO-2022-JP");
        // the escape sequences to and from the character set of the character are bytes of the field, also the one
        // back to ASCII just before the '&', and at the end of the form
        for (String value : new String[]{"\u3046b", "\u3046"}) {
            byte[] field = ("a=" + value).getBytes(charset);
            for (String form : new String[]{"a=" + value + "&c=1", "c=1&a=" + value}) {
                byte[] bytes = form.getBytes(charset);
                assertEquals(2, decode(bytes, charset, false, new ApiGatewayFormDecoder.UrlEncodedLimits(-1, field.length)).size(), form);
                assertThrows(ContentLengthExceededException.class, () -> decode(bytes, charset, false, new ApiGatewayFormDecoder.UrlEncodedLimits(-1, field.length - 1)), form);
            }
        }
    }

    @Test
    void aPartAtTheLimitsOfAPartWithTheMostTransportPaddingIsReadInAnyBytes() {
        String headers = "Content-Disposition: form-data; name=\"a\"\r\n";
        String header = "X-Pad: " + "h".repeat(128 - headers.length() - "X-Pad: \r\n\r\n".length()) + "\r\n";
        String value = "v".repeat(64);
        // the transport padding the reader allows after the delimiter
        String form = "--" + BOUNDARY + " ".repeat(256) + "\r\n" + headers + header + "\r\n" + value
            + "\r\n--" + BOUNDARY + " ".repeat(256) + "\r\n" + part("b", "1") + "\r\n--" + BOUNDARY + "--\r\n";
        byte[] bytes = form.getBytes(StandardCharsets.UTF_8);
        MultipartReader.Limits limits = new MultipartReader.Limits(-1, 128, 64, -1);

        for (int size : new int[]{1, 7, 64, bytes.length}) {
            List<ReadBuffer> buffers = new ArrayList<>();
            for (int i = 0; i < bytes.length; i += size) {
                buffers.add(buffer(bytes, i, Math.min(bytes.length, i + size)));
            }
            assertEquals(List.of("a=" + value, "b=1"), ApiGatewayFormDecoder.multipart(Flux.fromIterable(buffers), CONTENT_TYPE, limits)
                .map(ApiGatewayFormDecoderTest::text).collectList().block(), "buffers of " + size);
        }
    }

    @Test
    void thePreambleAndTheEpilogueOfAMultipartFormAreOnlyHeldToTheLimitOfTheForm() {
        String padding = "x".repeat(1024);
        byte[] parts = multipart(part("a", "1"));
        byte[] form = (padding + "\r\n" + new String(parts, StandardCharsets.UTF_8) + padding).getBytes(StandardCharsets.UTF_8);
        MultipartReader.Limits limits = new MultipartReader.Limits(-1, 128, 10, -1);

        List<ReadBuffer> buffers = new ArrayList<>();
        for (int i = 0; i < form.length; i += 100) {
            buffers.add(buffer(form, i, Math.min(form.length, i + 100)));
        }
        assertEquals(List.of("a=1"), ApiGatewayFormDecoder.multipart(Flux.fromIterable(buffers), CONTENT_TYPE, limits)
            .map(ApiGatewayFormDecoderTest::text).collectList().block());
    }

    @Test
    void aPartWhoseEndIsNotReadIsRefusedOnceItExceedsTheLimitsOfAPart() {
        MultipartReader.Limits limits = new MultipartReader.Limits(-1, 128, 10, -1);
        Sinks.Many<ReadBuffer> bytes = Sinks.many().unicast().onBackpressureBuffer();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        List<String> fields = new CopyOnWriteArrayList<>();
        ApiGatewayFormDecoder.multipart(bytes.asFlux(), CONTENT_TYPE, limits)
            .subscribe(field -> fields.add(text(field)), failure::set);
        byte[] first = ("--" + BOUNDARY + "\r\n" + part("a", "1") + "\r\n--" + BOUNDARY + "\r\n" + part("b", "")).getBytes(StandardCharsets.UTF_8);
        bytes.tryEmitNext(buffer(first, 0, first.length));
        assertNull(failure.get());

        // more bytes than a part with its delimiter and headers can have, without the delimiter that ends it
        byte[] rest = "2".repeat(1024).getBytes(StandardCharsets.UTF_8);
        bytes.tryEmitNext(buffer(rest, 0, rest.length));

        assertInstanceOf(ContentLengthExceededException.class, failure.get());
        // the part that ended was read
        assertEquals(List.of("a=1"), fields);
    }

    @Test
    void aMultipartFormIsRefusedOnceItExceedsTheLimitOfTheForm() {
        MultipartReader.Limits limits = new MultipartReader.Limits(-1, -1, -1, 128);
        Sinks.Many<ReadBuffer> bytes = Sinks.many().unicast().onBackpressureBuffer();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        ApiGatewayFormDecoder.multipart(bytes.asFlux(), CONTENT_TYPE, limits).subscribe(RawFormField::close, failure::set);
        byte[] first = ("--" + BOUNDARY + "\r\n" + part("a", "1".repeat(32))).getBytes(StandardCharsets.UTF_8);
        bytes.tryEmitNext(buffer(first, 0, first.length));
        assertNull(failure.get());

        byte[] rest = "1".repeat(64).getBytes(StandardCharsets.UTF_8);
        bytes.tryEmitNext(buffer(rest, 0, rest.length));

        assertInstanceOf(ContentLengthExceededException.class, failure.get());
    }

    private static Flux<RawFormField> multipart(byte[] form, MultipartReader.Limits limits) {
        return ApiGatewayFormDecoder.multipart(Flux.just(ReadBufferFactory.getJdkFactory().adapt(form)), CONTENT_TYPE, limits);
    }

    static String part(String name, String value) {
        return "Content-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value;
    }

    static byte[] multipart(String... parts) {
        StringBuilder form = new StringBuilder();
        for (String part : parts) {
            form.append("--").append(BOUNDARY).append("\r\n").append(part).append("\r\n");
        }
        return form.append("--").append(BOUNDARY).append("--\r\n").toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String text(RawFormField field) {
        try (field) {
            return field.metadata().name() + "=" + ((AvailableByteBody) field.byteBody()).toString(StandardCharsets.UTF_8);
        }
    }

    private static List<String> decode(String form, boolean encoded) {
        return decode(form.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8, encoded);
    }

    private static List<String> decode(byte[] form, Charset charset, boolean encoded) {
        return decode(form, charset, encoded, ApiGatewayFormDecoder.UrlEncodedLimits.UNLIMITED);
    }

    private static List<String> decode(byte[] form, Charset charset, boolean encoded, ApiGatewayFormDecoder.UrlEncodedLimits limits) {
        List<RawFormField> fields = ApiGatewayFormDecoder.urlEncoded(form, charset, encoded, limits);
        return fields.stream().map(field -> text(field, charset)).toList();
    }

    private static String text(RawFormField field, Charset charset) {
        try (field) {
            return field.metadata().name() + "=" + ((AvailableByteBody) field.byteBody()).toString(charset);
        }
    }

    private static ReadBuffer buffer(byte[] bytes, int from, int to) {
        return ReadBufferFactory.getJdkFactory().adapt(Arrays.copyOfRange(bytes, from, to));
    }

    private static int indexOf(byte[] array, byte[] target) {
        for (int i = 0; i + target.length <= array.length; i++) {
            if (Arrays.equals(array, i, i + target.length, target, 0, target.length)) {
                return i;
            }
        }
        throw new IllegalArgumentException("Not found");
    }
}
