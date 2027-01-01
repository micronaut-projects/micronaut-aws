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
package io.micronaut.function.aws.proxy.payload2;

import io.micronaut.context.BeanProvider;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.bind.ArgumentBinder;
import io.micronaut.core.bind.annotation.Bindable;
import io.micronaut.core.convert.ArgumentConversionContext;
import io.micronaut.core.io.buffer.ReadBufferFactory;
import io.micronaut.core.type.Argument;
import io.micronaut.function.aws.proxy.ApiGatewayServletRequest;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.bind.binders.TypedRequestArgumentBinder;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.http.form.MalformedMultipartException;
import io.micronaut.http.form.MultipartReader;
import io.micronaut.http.multipart.CompletedFileUpload;
import io.micronaut.http.multipart.FormFieldMetadata;
import io.micronaut.http.server.HttpServerConfiguration;
import io.micronaut.http.server.binding.CompletedFileUploadBinder;
import io.micronaut.http.server.multipart.FormFactory;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.util.Optional;

/**
 * Binds multipart file parts from API Gateway V2 events to {@link CompletedFileUpload} arguments.
 *
 * <p>A Lambda event carries the complete request body, so there is no HTTP server involved that could parse it.
 * This binder reads the decoded body bytes with the {@link MultipartReader} of core, the reader that also decodes
 * the forms of {@link ApiGatewayServletRequest}, with the same limits: see
 * {@link ApiGatewayServletRequest#multipartLimits(HttpServerConfiguration)}. The whole body is read, so that a
 * malformed or truncated body is rejected. Requests that did not originate from a Lambda event are passed to the
 * original binder, when one was available.</p>
 *
 * <p>The configured {@code micronaut.server.multipart.max-file-size} is also enforced against the selected part
 * before it is copied. This is not a streaming request memory limit: the Lambda event already holds the whole body
 * in memory, and a successful upload copies the selected part once more.</p>
 *
 * @since 5.2.0
 */
@Internal
@Singleton
public class LambdaCompletedFileUploadBinder implements TypedRequestArgumentBinder<CompletedFileUpload> {

    private final long maxFileSize;
    private final MultipartReader.Limits limits;
    private final ArgumentBinder<CompletedFileUpload, HttpRequest<?>> delegate;

    /**
     * Requests that are not Lambda events, for example those of the other API Gateway adapters, are bound by the
     * binder of the server, as they would be without this binder.
     *
     * @param configuration The configuration of the server, {@code null} for the defaults
     * @param formFactory   The form utilities of the binder of the server
     */
    @Inject
    public LambdaCompletedFileUploadBinder(@Nullable HttpServerConfiguration configuration,
                                           BeanProvider<FormFactory> formFactory) {
        this(configuration, new CompletedFileUploadBinder(formFactory));
    }

    /**
     * @param configuration The configuration of the server, {@code null} for the defaults
     * @param delegate      The binder for requests that are not Lambda events
     */
    public LambdaCompletedFileUploadBinder(@Nullable HttpServerConfiguration configuration,
                                           ArgumentBinder<CompletedFileUpload, HttpRequest<?>> delegate) {
        this.maxFileSize = configuration == null
            ? HttpServerConfiguration.MultipartConfiguration.DEFAULT_MAX_FILE_SIZE
            : configuration.getMultipart().getMaxFileSize();
        this.limits = ApiGatewayServletRequest.multipartLimits(configuration);
        this.delegate = delegate;
    }

    @Override
    public Argument<CompletedFileUpload> argumentType() {
        return Argument.of(CompletedFileUpload.class);
    }

    @Override
    public BindingResult<CompletedFileUpload> bind(ArgumentConversionContext<CompletedFileUpload> context, HttpRequest<?> request) {
        if (!(request instanceof APIGatewayV2HTTPEventServletRequest<?> lambdaRequest)) {
            return delegate.bind(context, request);
        }
        MediaType contentType = request.getContentType()
            .filter(type -> type.equals(MediaType.MULTIPART_FORM_DATA_TYPE))
            .orElse(null);
        if (contentType == null) {
            return BindingResult.unsatisfied();
        }
        String name = context.getArgument().getAnnotationMetadata().stringValue(Bindable.class)
            .orElse(context.getArgument().getName());
        byte[] body;
        try {
            body = lambdaRequest.getBodyBytes();
        } catch (IOException e) {
            return BindingResult.empty();
        }
        CompletedFileUpload result;
        try (MultipartReader reader = MultipartReader.of(new ByteArrayInputStream(body), contentType, limits)) {
            result = read(reader, name);
        } catch (IllegalArgumentException | MalformedMultipartException e) {
            // no valid boundary, or a malformed or truncated body
            HttpStatusException badRequest = new HttpStatusException(HttpStatus.BAD_REQUEST, "Invalid multipart request");
            badRequest.initCause(e);
            throw badRequest;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return result == null ? BindingResult.empty() : () -> Optional.of(result);
    }

    /**
     * Reads the whole body, including the closing delimiter, so that truncated requests are rejected.
     *
     * @return The first part named {@code name}, or {@code null} if there is none or it is not a file
     */
    private @Nullable CompletedFileUpload read(MultipartReader reader, String name) throws IOException {
        CompletedFileUpload selected = null;
        boolean found = false;
        MultipartReader.Part part;
        while ((part = reader.next()) != null) {
            if (found || !name.equals(part.name())) {
                // the reader skips the rest of the part
                continue;
            }
            found = true;
            String filename = part.fileName();
            if (filename == null) {
                continue;
            }
            byte[] content = readFile(part);
            selected = CompletedFileUpload.ofMemory(
                new FormFieldMetadata(name, filename, part.contentType().orElse(null)),
                ReadBufferFactory.getJdkFactory().copyOf(ByteBuffer.wrap(content)));
        }
        return selected;
    }

    private byte[] readFile(MultipartReader.Part part) throws IOException {
        if (maxFileSize < 0) {
            return part.body().readAllBytes();
        }
        byte[] content = part.body().readNBytes((int) Math.min(maxFileSize + 1, Integer.MAX_VALUE - 8));
        if (content.length > maxFileSize) {
            throw new HttpStatusException(HttpStatus.REQUEST_ENTITY_TOO_LARGE, "File exceeds maximum size");
        }
        return content;
    }
}
