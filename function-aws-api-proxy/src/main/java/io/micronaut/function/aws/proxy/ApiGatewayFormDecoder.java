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
import io.micronaut.core.util.ArrayUtils;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.body.stream.AvailableByteArrayBody;
import io.micronaut.http.exceptions.ContentLengthExceededException;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.http.form.MalformedMultipartException;
import io.micronaut.http.form.MultipartReader;
import io.micronaut.http.multipart.FormFieldMetadata;
import io.micronaut.http.multipart.RawFormField;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;

/**
 * Decodes the fields of a form from the body of an event as its bytes are read: a multipart form with the
 * {@link MultipartReader} of core, see {@link MultipartDecoder}, a URL-encoded form at its {@code &}, see
 * {@link UrlEncodedDecoder}.
 *
 * @author Denis Stepanov
 * @since 5.2.0
 */
@Internal
final class ApiGatewayFormDecoder {

    private static final Logger LOG = LoggerFactory.getLogger(ApiGatewayFormDecoder.class);

    /**
     * The canonical names of the charsets besides ISO-8859-x and windows-125x in which a {@code 0x26} byte is always a
     * {@code &}: the bytes of their multibyte characters after the first are {@code 0x30} or above.
     */
    private static final Set<String> BYTE_SPLIT_CHARSETS = Set.of("UTF-8", "US-ASCII", "KOI8-R", "KOI8-U",
        "Shift_JIS", "windows-31j", "EUC-JP", "EUC-KR", "GBK", "GB2312", "GB18030", "Big5", "Big5-HKSCS");

    private ApiGatewayFormDecoder() {
    }

    /**
     * @param bytes   The bytes of a URL-encoded form
     * @param charset The charset of the form
     * @param encoded Whether the values are kept as they appear in the body
     * @param limits  The limits of the form
     * @return The fields, in the order of the form
     */
    static List<RawFormField> urlEncoded(byte[] bytes, Charset charset, boolean encoded, UrlEncodedLimits limits) {
        UrlEncodedDecoder decoder = new UrlEncodedDecoder(charset, encoded, limits);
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
     * @param bytes       The bytes of a multipart form
     * @param contentType The content type of the form, with its boundary
     * @param limits      The limits of the form
     * @return The parts, in the order of the form
     */
    static List<RawFormField> multipart(byte[] bytes, MediaType contentType, MultipartReader.Limits limits) {
        MultipartDecoder decoder;
        try {
            decoder = new MultipartDecoder(contentType, limits);
        } catch (IllegalArgumentException e) {
            // no valid boundary
            throw multipartFailure(e);
        }
        List<RawFormField> fields = new ArrayList<>();
        try {
            decoder.feed(ReadBufferFactory.getJdkFactory().adapt(bytes)).forEach(fields::add);
            decoder.finish().forEach(fields::add);
        } catch (RuntimeException e) {
            fields.forEach(RawFormField::close);
            throw e;
        }
        return fields;
    }

    /**
     * @param buffers The bytes of a URL-encoded form, released by the returned publisher
     * @param charset The charset of the form
     * @param encoded Whether the values are kept as they appear in the body
     * @param limits  The limits of the form
     * @return The fields, each decoded once it is read and requested
     */
    static Flux<RawFormField> urlEncoded(Publisher<ReadBuffer> buffers, Charset charset, boolean encoded, UrlEncodedLimits limits) {
        return Flux.defer(() -> {
                UrlEncodedDecoder decoder = new UrlEncodedDecoder(charset, encoded, limits);
                return Flux.from(buffers)
                    .concatMapIterable(decoder::feed, 1)
                    .concatWith(Flux.defer(() -> Flux.fromIterable(decoder.finish())));
            })
            .doOnDiscard(ReadBuffer.class, ReadBuffer::close)
            .doOnDiscard(RawFormField.class, RawFormField::close);
    }

    /**
     * @param buffers     The bytes of a multipart form, released by the returned publisher
     * @param contentType The content type of the form, with its boundary
     * @param limits      The limits of the form
     * @return The parts, each read once the bytes up to its end are read and it is requested
     */
    static Flux<RawFormField> multipart(Publisher<ReadBuffer> buffers, MediaType contentType, MultipartReader.Limits limits) {
        return Flux.defer(() -> {
                MultipartDecoder decoder;
                try {
                    decoder = new MultipartDecoder(contentType, limits);
                } catch (IllegalArgumentException e) {
                    // no valid boundary
                    return Flux.error(multipartFailure(e));
                }
                return Flux.from(buffers)
                    .concatMapIterable(decoder::feed, 1)
                    .concatWith(Flux.defer(() -> Flux.fromIterable(decoder.finish())));
            })
            .doOnDiscard(ReadBuffer.class, ReadBuffer::close)
            .doOnDiscard(RawFormField.class, RawFormField::close);
    }

    /**
     * @param e The failure of the multipart reader
     * @return The failure to answer: a malformed body is a bad request, whose details are only logged
     */
    private static RuntimeException multipartFailure(Exception e) {
        if (e instanceof RuntimeException runtime && !(e instanceof IllegalArgumentException)) {
            // e.g. a ContentLengthExceededException of a limit
            return runtime;
        }
        if (e instanceof MalformedMultipartException || e instanceof IllegalArgumentException) {
            if (LOG.isDebugEnabled()) {
                LOG.debug("Malformed multipart form body: {}", e.getMessage(), e);
            }
            HttpStatusException badRequest = new HttpStatusException(HttpStatus.BAD_REQUEST, "Malformed form body");
            badRequest.initCause(e);
            return badRequest;
        }
        return new UncheckedIOException((IOException) e);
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
            // a bad request, as on the Netty server, whose details are only logged
            if (LOG.isDebugEnabled()) {
                LOG.debug("Malformed URL-encoded form body: {}", e.getMessage(), e);
            }
            HttpStatusException badRequest = new HttpStatusException(HttpStatus.BAD_REQUEST, "Malformed form body");
            badRequest.initCause(e);
            throw badRequest;
        }
    }

    /**
     * The limits of a URL-encoded form, like on the Netty server.
     *
     * @param maxFields    The maximum number of fields, or a negative number for no limit
     * @param maxFieldSize The maximum number of bytes of a field before it is decoded, or a negative number for no
     *                     limit. In a charset whose bytes are not split at {@code 0x26}, see
     *                     {@link UrlEncodedDecoder#splitsAtBytes(Charset)}, the maximum number of characters, which
     *                     are no more than its bytes
     */
    record UrlEncodedLimits(int maxFields, long maxFieldSize) {

        /**
         * No limits.
         */
        static final UrlEncodedLimits UNLIMITED = new UrlEncodedLimits(-1, -1);
    }

    /**
     * Decodes the fields of a URL-encoded form as its bytes are read, like the Netty server: a field is decoded once
     * its {@code &}, or the end of the form, is read, and only when it is requested, and only the bytes of the
     * buffer being read and of the field being read are held, never the whole form. In a charset where a
     * {@code 0x26} byte is not always a {@code &}, the bytes are decoded to characters as they are read, and the
     * characters are split at their {@code &}.
     */
    static final class UrlEncodedDecoder {

        private final Charset charset;
        private final boolean encoded;
        private final UrlEncodedLimits limits;
        /**
         * Whether a {@code &} can only be the byte {@code 0x26} in the charset, and the byte {@code 0x26} only a
         * {@code &}: otherwise the form is split once decoded to characters.
         */
        private final boolean splitsAtBytes;
        /**
         * The bytes of the field being read, if the form is split at its bytes.
         */
        private final ByteArrayOutputStream pending = new ByteArrayOutputStream();
        /**
         * The characters of the field being read, if the form is split at its characters.
         */
        private final StringBuilder pendingChars = new StringBuilder();
        /**
         * Decodes the bytes to characters across buffers, if the form is split at its characters: like
         * {@link String#String(byte[], Charset)}, a malformed or unmappable sequence is replaced.
         */
        private final @Nullable CharsetDecoder charDecoder;
        /**
         * The bytes of a character whose last bytes are in the next buffer.
         */
        private byte[] leftover = ArrayUtils.EMPTY_BYTE_ARRAY;
        private int fields;

        private UrlEncodedDecoder(Charset charset, boolean encoded, UrlEncodedLimits limits) {
            this.charset = charset;
            this.encoded = encoded;
            this.limits = limits;
            this.splitsAtBytes = splitsAtBytes(charset);
            this.charDecoder = splitsAtBytes ? null : charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE);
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
            byte[] array;
            try (buffer) {
                array = buffer.toArray();
            }
            if (splitsAtBytes) {
                // not a collection, so that an iteration cancelled after a field does not decode the rest
                return () -> new Fields(array);
            }
            char[] chars = decodeChars(array, false);
            return () -> new CharFields(chars);
        }

        /**
         * @return The fields the end of the form ends
         */
        List<RawFormField> finish() {
            List<RawFormField> result = new ArrayList<>();
            try {
                if (splitsAtBytes) {
                    if (pending.size() > 0) {
                        result.add(pendingField());
                    }
                } else {
                    // the bytes of an incomplete character at the end, replaced like by String#String(byte[], Charset)
                    new CharFields(decodeChars(ArrayUtils.EMPTY_BYTE_ARRAY, true)).forEachRemaining(result::add);
                    if (!pendingChars.isEmpty()) {
                        result.add(pendingCharsField());
                    }
                }
            } catch (RuntimeException e) {
                result.forEach(RawFormField::close);
                throw e;
            }
            return result;
        }

        /**
         * @param array       The next bytes of the form
         * @param endOfInput  Whether they are the last
         * @return The characters of the bytes read so far that were not decoded yet: the bytes of a character whose
         * last bytes are not read yet are kept for the next bytes
         */
        private char[] decodeChars(byte[] array, boolean endOfInput) {
            CharsetDecoder decoder = Objects.requireNonNull(charDecoder);
            ByteBuffer in;
            if (leftover.length == 0) {
                in = ByteBuffer.wrap(array);
            } else {
                in = ByteBuffer.allocate(leftover.length + array.length).put(leftover).put(array).flip();
            }
            CharBuffer out = CharBuffer.allocate((int) Math.ceil(in.remaining() * (double) decoder.maxCharsPerByte()) + 2);
            while (true) {
                CoderResult result = decoder.decode(in, out, endOfInput);
                if (result.isOverflow()) {
                    out = grow(out);
                    continue;
                }
                // with replacements, an underflow: the rest is an incomplete character
                break;
            }
            if (endOfInput) {
                while (decoder.flush(out).isOverflow()) {
                    out = grow(out);
                }
                leftover = ArrayUtils.EMPTY_BYTE_ARRAY;
            } else {
                leftover = new byte[in.remaining()];
                in.get(leftover);
            }
            out.flip();
            char[] chars = new char[out.remaining()];
            out.get(chars);
            return chars;
        }

        private static CharBuffer grow(CharBuffer out) {
            CharBuffer larger = CharBuffer.allocate(out.capacity() * 2 + 16);
            out.flip();
            return larger.put(out);
        }

        private void checkFieldSize(long size) {
            if (limits.maxFieldSize() >= 0 && size > limits.maxFieldSize()) {
                throw new ContentLengthExceededException("Length of buffered form field exceeds configured limit");
            }
        }

        private RawFormField emit(String pair) {
            if (limits.maxFields() >= 0 && ++fields > limits.maxFields()) {
                throw new ContentLengthExceededException("Number of form fields exceeds configured limit");
            }
            return urlEncodedField(pair, charset, encoded);
        }

        private RawFormField pendingField() {
            String pair = pending.toString(charset);
            pending.reset();
            return emit(pair);
        }

        private RawFormField pendingCharsField() {
            String pair = pendingChars.toString();
            pendingChars.setLength(0);
            return emit(pair);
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
                    checkFieldSize(pending.size());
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

        /**
         * The fields the characters of a buffer end: the characters up to the next {@code &} are only scanned to
         * know whether there is a next field, the field is decoded by {@link #next()}, its escapes in the charset of
         * the form.
         */
        private final class CharFields implements Iterator<RawFormField> {

            private final char[] chars;
            private int position;
            private boolean ready;

            private CharFields(char[] chars) {
                this.chars = chars;
            }

            @Override
            public boolean hasNext() {
                while (!ready && position < chars.length) {
                    int start = position;
                    int end = start;
                    while (end < chars.length && chars[end] != '&') {
                        end++;
                    }
                    pendingChars.append(chars, start, end - start);
                    checkFieldSize(pendingChars.length());
                    if (end == chars.length) {
                        // the rest of the field is in the next bytes
                        position = end;
                    } else {
                        position = end + 1;
                        ready = !pendingChars.isEmpty();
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
                return pendingCharsField();
            }
        }
    }

    /**
     * Decodes the parts of a multipart form as its bytes are read, with the {@link MultipartReader} of core: a part
     * is read once the bytes up to the boundary that ends it are read, and only when it is requested, so that the
     * limits of the form and the limits and the cancellation of the binders stop the reading of the rest. The
     * reader is only given the bytes read so far, which are held until it read them.
     */
    static final class MultipartDecoder {

        private static final byte CR = '\r';
        private static final byte LF = '\n';
        private static final byte DASH = '-';

        private final MultipartReader reader;
        private final Input input = new Input();
        /**
         * {@code CRLF--boundary}.
         */
        private final byte[] delimiter;
        /**
         * The bytes read after the last position scanned for a delimiter: fewer than a delimiter and the two bytes
         * that tell whether it is the close delimiter. Like for the reader, the first delimiter need not be preceded
         * by a line break, so the scan starts as if it were.
         */
        private byte[] window = {CR, LF};
        /**
         * The number of delimiters read, up to the close delimiter.
         */
        private int delimiters;
        private boolean closeDelimiterRead;
        private int parts;

        /**
         * @param contentType The content type of the form, with its boundary
         * @param limits      The limits of the form
         * @throws IllegalArgumentException if the content type has no valid boundary
         */
        MultipartDecoder(MediaType contentType, MultipartReader.Limits limits) {
            this.reader = MultipartReader.of(input, contentType, limits);
            this.delimiter = ("\r\n--" + contentType.getParametersMap().get("boundary")).getBytes(StandardCharsets.ISO_8859_1);
        }

        /**
         * @param buffer The next bytes of the form, released by this method
         * @return The parts the bytes read so far end, each read once it is iterated to: the returned iterable is to
         * be iterated once, and before the next bytes are fed
         */
        Iterable<RawFormField> feed(ReadBuffer buffer) {
            byte[] array;
            try (buffer) {
                array = buffer.toArray();
            }
            if (array.length == 0) {
                return Collections.emptyList();
            }
            input.add(array);
            scan(array);
            // not a collection, so that an iteration cancelled after a part does not read the rest
            return () -> new Iterator<>() {
                @Override
                public boolean hasNext() {
                    // the next part ends at the delimiter after the one it starts with
                    return parts + 2 <= delimiters;
                }

                @Override
                public RawFormField next() {
                    if (!hasNext()) {
                        throw new NoSuchElementException();
                    }
                    RawFormField field = readPart();
                    if (field == null) {
                        // the reader found the end of the form before the delimiter of the part, e.g. in its headers
                        throw multipartFailure(new MalformedMultipartException("The multipart body ended before a part that follows"));
                    }
                    return field;
                }
            };
        }

        /**
         * @return The parts after the end of the form is read, each read once it is iterated to
         */
        Iterable<RawFormField> finish() {
            input.complete();
            return () -> new Iterator<>() {
                private @Nullable RawFormField next;
                private boolean done;

                @Override
                public boolean hasNext() {
                    if (next == null && !done) {
                        next = readPart();
                        done = next == null;
                    }
                    return next != null;
                }

                @Override
                public RawFormField next() {
                    if (!hasNext()) {
                        throw new NoSuchElementException();
                    }
                    RawFormField field = next;
                    next = null;
                    return field;
                }
            };
        }

        private @Nullable RawFormField readPart() {
            try {
                MultipartReader.Part part = reader.next();
                if (part == null) {
                    return null;
                }
                byte[] content = part.body().readAllBytes();
                parts++;
                return field(new FormFieldMetadata(part.name(), part.fileName(), part.contentType().orElse(null), part.headers()), content);
            } catch (IOException | RuntimeException e) {
                throw multipartFailure(e);
            }
        }

        /**
         * Counts the delimiters in the bytes read so far, up to the close delimiter.
         */
        private void scan(byte[] array) {
            if (closeDelimiterRead) {
                return;
            }
            int length = window.length + array.length;
            int i = 0;
            while (i + delimiter.length + 2 <= length) {
                if (delimiterAt(array, i)) {
                    delimiters++;
                    if (byteAt(array, i + delimiter.length) == DASH && byteAt(array, i + delimiter.length + 1) == DASH) {
                        closeDelimiterRead = true;
                        window = ArrayUtils.EMPTY_BYTE_ARRAY;
                        return;
                    }
                    i += delimiter.length;
                } else {
                    i++;
                }
            }
            byte[] rest = new byte[length - i];
            for (int j = 0; j < rest.length; j++) {
                rest[j] = byteAt(array, i + j);
            }
            window = rest;
        }

        private boolean delimiterAt(byte[] array, int index) {
            for (int j = 0; j < delimiter.length; j++) {
                if (byteAt(array, index + j) != delimiter[j]) {
                    return false;
                }
            }
            return true;
        }

        /**
         * @return The byte at the index in the window followed by the array
         */
        private byte byteAt(byte[] array, int index) {
            return index < window.length ? window[index] : array[index - window.length];
        }
    }

    /**
     * The bytes of a multipart form read so far, for the {@link MultipartReader}. A part is only read once the
     * delimiter that ends it is read, so the reader only asks for more bytes than were read for a malformed part,
     * e.g. one whose headers do not end before that delimiter.
     */
    private static final class Input extends InputStream {

        private final ArrayDeque<byte[]> arrays = new ArrayDeque<>();
        private int position;
        private boolean complete;

        void add(byte[] array) {
            arrays.add(array);
        }

        void complete() {
            complete = true;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) == -1 ? -1 : one[0] & 0xFF;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) {
                return 0;
            }
            byte[] head = arrays.peekFirst();
            if (head == null) {
                if (complete) {
                    return -1;
                }
                throw new MalformedMultipartException("A part of the multipart body does not end at the delimiter that follows it");
            }
            int n = Math.min(len, head.length - position);
            System.arraycopy(head, position, b, off, n);
            position += n;
            if (position == head.length) {
                arrays.pollFirst();
                position = 0;
            }
            return n;
        }
    }
}
