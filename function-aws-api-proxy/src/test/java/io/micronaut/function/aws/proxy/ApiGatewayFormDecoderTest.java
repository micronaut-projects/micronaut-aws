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

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ApiGatewayFormDecoderTest {

    static final String BOUNDARY = "boundary42";
    private static final MediaType CONTENT_TYPE = MediaType.of(MediaType.MULTIPART_FORM_DATA + "; boundary=" + BOUNDARY);

    @Test
    void aMalformedEscapeInAValueIsRefusedWhetherTheValueIsDecodedOrNot() {
        for (boolean encoded : new boolean[]{false, true}) {
            for (String form : new String[]{"name=%zz", "name=abc%", "name=abc%4", "ok=1&name=%G1"}) {
                HttpStatusException e = assertThrows(HttpStatusException.class, () -> decode(form, encoded), form + " " + encoded);
                assertEquals(HttpStatus.BAD_REQUEST, e.getStatus(), form + " " + encoded);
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
        List<RawFormField> fields = ApiGatewayFormDecoder.decode(MediaType.APPLICATION_FORM_URLENCODED_TYPE, form, charset, encoded);
        return fields.stream().map(field -> {
            try (field) {
                return field.metadata().name() + "=" + ((AvailableByteBody) field.byteBody()).toString(charset);
            }
        }).toList();
    }
}
