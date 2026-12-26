package io.micronaut.function.aws.proxy.test

import io.micronaut.http.MediaType
import spock.lang.Specification

import java.nio.charset.StandardCharsets

class BodyUtilsSpec extends Specification {

    void 'the bytes of a body are its text'() {
        expect:
        BodyUtils.bodyAsString(null, { MediaType.TEXT_PLAIN_TYPE }, { StandardCharsets.UTF_8 }, { 'text'.getBytes(StandardCharsets.UTF_8) }) == Optional.of('text')
    }

    void 'a form is encoded like the HTTP client encodes it'() {
        given:
        Map<String, Object> form = new LinkedHashMap<>()
        form.put('name', 'Fred Flintstone')
        form.put('pets', ['Dino', 'Baby Puss'])
        form.put('empty', null)

        expect:
        BodyUtils.bodyAsString(null, { MediaType.APPLICATION_FORM_URLENCODED_TYPE }, { StandardCharsets.UTF_8 }, { form }) ==
            Optional.of('name=Fred+Flintstone&pets=Dino&pets=Baby+Puss&empty=')
    }

    void 'a body of another media type that is no text is not written'() {
        expect:
        BodyUtils.bodyAsString(null, { MediaType.APPLICATION_XML_TYPE }, { StandardCharsets.UTF_8 }, { [name: 'Fred'] }) == Optional.empty()
    }
}
