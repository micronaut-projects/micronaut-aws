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

import io.micronaut.context.BeanProvider;
import io.micronaut.context.annotation.Replaces;
import io.micronaut.context.annotation.Secondary;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.ServerHttpRequest;
import io.micronaut.http.body.MessageBodyHandlerRegistry;
import io.micronaut.http.server.binding.ServerBodyAnnotationBinder;
import io.micronaut.http.server.binding.ServerRequestBody;
import io.micronaut.http.server.multipart.FormFactory;
import io.micronaut.servlet.http.ParsedBodyHolder;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

/**
 * The body binder of the server for the requests of an event: the body is read from the bytes of the event, unless
 * a filter set it. The body an {@link ApiGatewayServletRequest} decodes lazily for {@link HttpRequest#getBody()} is
 * not a body a filter set.
 *
 * <p>Secondary, so that the binder of another runtime on the class path, e.g. of the Netty server, is used for its
 * requests instead.</p>
 *
 * @param <T> The bound type
 * @author Denis Stepanov
 * @since 5.2.0
 */
@Internal
@Singleton
@Secondary
@Replaces(ServerBodyAnnotationBinder.class)
final class ApiGatewayBodyAnnotationBinder<T> extends ServerBodyAnnotationBinder<T> {

    ApiGatewayBodyAnnotationBinder(ConversionService conversionService,
                                   MessageBodyHandlerRegistry bodyHandlerRegistry,
                                   BeanProvider<FormFactory> formFactory) {
        super(conversionService, bodyHandlerRegistry, formFactory);
    }

    @Override
    public @Nullable ServerHttpRequest<?> bodyOf(HttpRequest<?> source) {
        ServerHttpRequest<?> server = ServerRequestBody.of(source);
        if (server instanceof ApiGatewayServletRequest<?, ?, ?> || server instanceof ApiGatewayServletRequest<?, ?, ?>.MutableView) {
            // the bytes of the event, which are not the body once a filter set it, see DirectByteBodyAccess.
            // The request and its mutable view decode a body lazily for getBody(), which is not a body a filter set
            return server;
        }
        return super.bodyOf(source);
    }

    @Override
    @SuppressWarnings("unchecked")
    protected void cacheDecodedBody(HttpRequest<?> request, ServerHttpRequest<?> server, @Nullable Object value) {
        // the body of the request itself, which HttpRequest#getBody() then returns, e.g. to an error route
        if (value != null && request == server && server instanceof ParsedBodyHolder<?> holder) {
            ((ParsedBodyHolder<Object>) holder).setParsedBody(value);
        }
    }
}
