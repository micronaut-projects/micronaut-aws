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
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;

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

    /**
     * The canonical names of the charsets besides ISO-8859-x and windows-125x in which a {@code 0x26} byte is always a
     * {@code &}: the bytes of their multibyte characters after the first are {@code 0x30} or above.
     */
    private static final Set<String> BYTE_SPLIT_CHARSETS = Set.of("UTF-8", "US-ASCII", "KOI8-R", "KOI8-U",
        "Shift_JIS", "windows-31j", "EUC-JP", "EUC-KR", "GBK", "GB2312", "GB18030", "Big5", "Big5-HKSCS");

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
        List<RawFormField> fields = new ArrayList<>();
        try {
            decoder.feed(ReadBufferFactory.getJdkFactory().adapt(bytes)).forEach(fields::add);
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

    /**
     * @param buffers The bytes of a URL-encoded form, released by the returned publisher
     * @param charset The charset of the form
     * @param encoded Whether the values are kept as they appear in the body
     * @return The fields, each decoded once it is read and requested
     */
    static Flux<RawFormField> urlEncoded(Publisher<ReadBuffer> buffers, Charset charset, boolean encoded) {
        return Flux.defer(() -> {
                UrlEncodedDecoder decoder = urlEncoded(charset, encoded);
                return Flux.from(buffers)
                    .concatMapIterable(decoder::feed, 1)
                    .concatWith(Flux.defer(() -> Flux.fromIterable(decoder.finish())));
            })
            .doOnDiscard(ReadBuffer.class, ReadBuffer::close)
            .doOnDiscard(RawFormField.class, RawFormField::close);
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
     * its {@code &}, or the end of the form, is read, and only when it is requested, and only the bytes of the
     * buffer being read and of the field being read are held, never the whole form.
     */
    static final class UrlEncodedDecoder {

        private final Charset charset;
        private final boolean encoded;
        /**
         * Whether a {@code &} can only be the byte {@code 0x26} in the charset, and the byte {@code 0x26} only a
         * {@code &}: otherwise the form is only split once it is read.
         */
        private final boolean splitsAtBytes;
        private final ByteArrayOutputStream pending = new ByteArrayOutputStream();

        private UrlEncodedDecoder(Charset charset, boolean encoded) {
            this.charset = charset;
            this.encoded = encoded;
            this.splitsAtBytes = splitsAtBytes(charset);
        }

        /**
         * @param charset A charset
         * @return Whether a {@code 0x26} byte is always a {@code &} in the charset: in an ASCII-compatible charset
         * where no byte of a multibyte character is in the ASCII range below {@code 0x30}, unlike in a stateful one
         * such as ISO-2022-JP, where a {@code 0x26} byte can be part of a character
         */
        private static boolean splitsAtBytes(Charset charset) {
            String name = charset.name();
            return BYTE_SPLIT_CHARSETS.contains(name) || name.startsWith("ISO-8859-") || name.startsWith("windows-125");
        }

        /**
         * @param buffer The next bytes of the form, released by this method
         * @return The fields they end, each decoded once it is iterated to: the returned iterable is to be iterated
         * once, and before the next bytes are fed
         */
        Iterable<RawFormField> feed(ReadBuffer buffer) {
            try (buffer) {
                if (!splitsAtBytes) {
                    buffer.transferTo(pending);
                    return Collections.emptyList();
                }
                byte[] array = buffer.toArray();
                // not a collection, so that an iteration cancelled after a field does not decode the rest
                return () -> new Fields(array);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        /**
         * @return The fields the end of the form ends
         */
        List<RawFormField> finish() {
            List<RawFormField> fields = new ArrayList<>();
            if (splitsAtBytes) {
                if (pending.size() > 0) {
                    fields.add(pendingField());
                }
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

        private RawFormField pendingField() {
            String pair = pending.toString(charset);
            pending.reset();
            return urlEncodedField(pair, charset, encoded);
        }

        /**
         * The fields a buffer ends: the bytes up to the next {@code &} are only scanned to know whether there is a
         * next field, the field is decoded by {@link #next()}.
         */
        private final class Fields implements Iterator<RawFormField> {

            private final byte[] array;
            private int position;
            private boolean ready;

            private Fields(byte[] array) {
                this.array = array;
            }

            @Override
            public boolean hasNext() {
                while (!ready && position < array.length) {
                    int start = position;
                    int end = start;
                    while (end < array.length && array[end] != '&') {
                        end++;
                    }
                    pending.write(array, start, end - start);
                    if (end == array.length) {
                        // the rest of the field is in the next bytes
                        position = end;
                    } else {
                        position = end + 1;
                        ready = pending.size() > 0;
                    }
                }
                return ready;
            }

            @Override
            public RawFormField next() {
                if (!hasNext()) {
                    throw new NoSuchElementException();
                }
                ready = false;
                return pendingField();
            }
        }
    }
}
