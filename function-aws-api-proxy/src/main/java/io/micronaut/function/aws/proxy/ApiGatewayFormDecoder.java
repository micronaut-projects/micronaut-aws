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
import io.micronaut.core.io.buffer.ReadBuffer;
import io.micronaut.core.io.buffer.ReadBufferFactory;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.body.stream.AvailableByteArrayBody;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.http.form.MultipartReader;
import io.micronaut.http.multipart.FormFieldMetadata;
import io.micronaut.http.multipart.RawFormField;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Decodes the fields of a form from the body of an event: a multipart form, which is always complete, with the
 * {@link MultipartReader} of core, a URL-encoded form at its {@code &} as its bytes are read, see
 * {@link UrlEncodedDecoder}.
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
        UrlEncodedDecoder decoder = urlEncoded(charset, encoded);
        List<RawFormField> fields = new ArrayList<>(decoder.feed(ReadBufferFactory.getJdkFactory().adapt(bytes)));
        try {
            fields.addAll(decoder.finish());
        } catch (RuntimeException e) {
            fields.forEach(RawFormField::close);
            throw e;
        }
        return fields;
    }

    /**
     * @param charset The charset of the form
     * @param encoded Whether the values are kept as they appear in the body
     * @return A decoder of the fields of a URL-encoded form, for the bytes of one form
     */
    static UrlEncodedDecoder urlEncoded(Charset charset, boolean encoded) {
        return new UrlEncodedDecoder(charset, encoded);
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

    private static RawFormField urlEncodedField(String pair, Charset charset, boolean encoded) {
        int equals = pair.indexOf('=');
        String name = decodeComponent(equals == -1 ? pair : pair.substring(0, equals), charset);
        String value = equals == -1 ? "" : pair.substring(equals + 1);
        // validated like the decoded value either way, as on the Netty server: a malformed escape is refused
        String decoded = decodeComponent(value, charset);
        if (!encoded) {
            value = decoded;
        }
        return field(new FormFieldMetadata(name, null, null), value.getBytes(charset));
    }

    private static String decodeComponent(String component, Charset charset) {
        try {
            return URLDecoder.decode(component, charset);
        } catch (IllegalArgumentException e) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "The form has a malformed escape: " + e.getMessage());
        }
    }

    /**
     * Decodes the fields of a URL-encoded form as its bytes are read, like the Netty server: a field is decoded once
     * its {@code &}, or the end of the form, is read, and only the bytes of the field being read are held, never the
     * whole form.
     */
    static final class UrlEncodedDecoder {

        private final Charset charset;
        private final boolean encoded;
        /**
         * Whether a {@code &} is the byte {@code 0x26} in the charset, as in any ASCII-compatible one: otherwise the
         * form is only split once it is read.
         */
        private final boolean splitsAtBytes;
        private final ByteArrayOutputStream pending = new ByteArrayOutputStream();

        private UrlEncodedDecoder(Charset charset, boolean encoded) {
            this.charset = charset;
            this.encoded = encoded;
            this.splitsAtBytes = Arrays.equals("&=".getBytes(charset), new byte[]{'&', '='});
        }

        /**
         * @param buffer The next bytes of the form, released by this method
         * @return The fields they end
         */
        List<RawFormField> feed(ReadBuffer buffer) {
            List<RawFormField> fields = new ArrayList<>();
            try (buffer) {
                if (!splitsAtBytes) {
                    buffer.transferTo(pending);
                    return fields;
                }
                // the bytes are read where they are if possible, rather than copied
                if (buffer.useFastHeapBuffer(bytes -> {
                    scan(bytes.array(), bytes.arrayOffset() + bytes.position(), bytes.arrayOffset() + bytes.limit(), fields);
                    return Boolean.TRUE;
                }) == null) {
                    byte[] array = buffer.toArray();
                    scan(array, 0, array.length, fields);
                }
                return fields;
            } catch (IOException e) {
                fields.forEach(RawFormField::close);
                throw new UncheckedIOException(e);
            } catch (RuntimeException e) {
                fields.forEach(RawFormField::close);
                throw e;
            }
        }

        /**
         * @return The fields the end of the form ends
         */
        List<RawFormField> finish() {
            List<RawFormField> fields = new ArrayList<>();
            if (splitsAtBytes) {
                pair(fields);
                return fields;
            }
            try {
                for (String pair : pending.toString(charset).split("&")) {
                    if (!pair.isEmpty()) {
                        fields.add(urlEncodedField(pair, charset, encoded));
                    }
                }
            } catch (RuntimeException e) {
                fields.forEach(RawFormField::close);
                throw e;
            }
            pending.reset();
            return fields;
        }

        private void scan(byte[] array, int from, int end, List<RawFormField> fields) {
            int start = from;
            for (int i = start; i < end; i++) {
                if (array[i] == '&') {
                    pending.write(array, start, i - start);
                    pair(fields);
                    start = i + 1;
                }
            }
            pending.write(array, start, end - start);
        }

        private void pair(List<RawFormField> fields) {
            if (pending.size() > 0) {
                String pair = pending.toString(charset);
                pending.reset();
                fields.add(urlEncodedField(pair, charset, encoded));
            }
        }
    }
}
