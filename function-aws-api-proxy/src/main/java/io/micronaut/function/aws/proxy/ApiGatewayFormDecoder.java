/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.function.aws.proxy;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.io.buffer.ByteArrayBufferFactory;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.body.stream.AvailableByteArrayBody;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.http.form.MultipartReader;
import io.micronaut.http.multipart.FormFieldMetadata;
import io.micronaut.http.multipart.RawFormField;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;

/**
 * Decodes the fields of a form from the body of an event, which is always complete: a multipart form with the
 * {@link MultipartReader} of core, a URL-encoded form at its {@code &}.
 *
 * @author Denis Stepanov
 * @since 5.2.0
 */
@Internal
final class ApiGatewayFormDecoder {

    private ApiGatewayFormDecoder() {
    }

    /**
     * @param contentType The content type of the form
     * @param bytes       Its bytes
     * @param charset     The charset of a URL-encoded form
     * @param encoded     Whether the values of a URL-encoded form are kept as they appear in the body
     * @return The fields, in the order of the form
     */
    static List<RawFormField> decode(MediaType contentType, byte[] bytes, Charset charset, boolean encoded) {
        if (MediaType.MULTIPART_FORM_DATA_TYPE.matches(contentType)) {
            return multipart(contentType, bytes);
        }
        return urlEncoded(bytes, charset, encoded);
    }

    private static List<RawFormField> urlEncoded(byte[] bytes, Charset charset, boolean encoded) {
        List<RawFormField> fields = new ArrayList<>();
        for (String pair : new String(bytes, charset).split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int equals = pair.indexOf('=');
            String name = decodeComponent(equals == -1 ? pair : pair.substring(0, equals), charset);
            String value = equals == -1 ? "" : pair.substring(equals + 1);
            // validated like the decoded value either way, as on the Netty server: a malformed escape is refused
            String decoded = decodeComponent(value, charset);
            if (!encoded) {
                value = decoded;
            }
            fields.add(field(new FormFieldMetadata(name, null, null), value.getBytes(charset)));
        }
        return fields;
    }

    private static List<RawFormField> multipart(MediaType contentType, byte[] bytes) {
        List<RawFormField> fields = new ArrayList<>();
        try (MultipartReader reader = MultipartReader.of(new ByteArrayInputStream(bytes), contentType, MultipartReader.Limits.UNLIMITED)) {
            MultipartReader.Part part;
            while ((part = reader.next()) != null) {
                byte[] content = part.body().readAllBytes();
                FormFieldMetadata metadata = new FormFieldMetadata(part.name(), part.fileName(), part.contentType().orElse(null), part.headers());
                fields.add(field(metadata, content));
            }
        } catch (IllegalArgumentException | IOException e) {
            fields.forEach(RawFormField::close);
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "The multipart form cannot be decoded: " + e.getMessage());
        }
        return fields;
    }

    private static RawFormField field(FormFieldMetadata metadata, byte[] content) {
        return new RawFormField(metadata, AvailableByteArrayBody.create(ByteArrayBufferFactory.INSTANCE, content));
    }

    private static String decodeComponent(String component, Charset charset) {
        try {
            return URLDecoder.decode(component, charset);
        } catch (IllegalArgumentException e) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "The form has a malformed escape: " + e.getMessage());
        }
    }
}
