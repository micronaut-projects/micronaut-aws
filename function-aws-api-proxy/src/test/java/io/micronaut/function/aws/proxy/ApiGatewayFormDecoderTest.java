package io.micronaut.function.aws.proxy;

import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.body.AvailableByteBody;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.http.multipart.RawFormField;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ApiGatewayFormDecoderTest {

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

    private static List<String> decode(String form, boolean encoded) {
        List<RawFormField> fields = ApiGatewayFormDecoder.decode(MediaType.APPLICATION_FORM_URLENCODED_TYPE,
            form.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8, encoded);
        return fields.stream().map(field -> {
            try (field) {
                return field.metadata().name() + "=" + ((AvailableByteBody) field.byteBody()).toString(StandardCharsets.UTF_8);
            }
        }).toList();
    }
}
