/*
 * Copyright 2017-2023 original authors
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
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.convert.value.MutableConvertibleValues;
import io.micronaut.core.convert.value.MutableConvertibleValuesMap;
import io.micronaut.core.execution.ExecutionFlow;
import io.micronaut.core.io.buffer.ByteArrayBufferFactory;
import io.micronaut.core.io.buffer.ByteBuffer;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.ArrayUtils;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.core.util.StringUtils;
import io.micronaut.core.util.SupplierUtil;
import io.micronaut.http.CaseInsensitiveMutableHttpHeaders;
import io.micronaut.http.FullHttpRequest;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpHeaders;
import io.micronaut.http.MutableHttpParameters;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.ServerHttpRequest;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.body.AsyncRequestBody;
import io.micronaut.http.body.AsyncRequestBodySource;
import io.micronaut.http.body.ByteBody;
import io.micronaut.http.body.CloseableByteBody;
import io.micronaut.http.body.DirectByteBodyAccess;
import io.micronaut.http.body.stream.AvailableByteArrayBody;
import io.micronaut.http.form.FormCapableHttpRequest;
import io.micronaut.http.multipart.RawFormField;
import io.micronaut.http.cookie.Cookie;
import io.micronaut.http.cookie.Cookies;
import io.micronaut.http.uri.UriBuilder;
import io.micronaut.servlet.http.ByteArrayByteBuffer;
import io.micronaut.servlet.http.MutableServletHttpRequest;
import io.micronaut.servlet.http.BodyBuilder;
import io.micronaut.servlet.http.ServletExchange;
import io.micronaut.servlet.http.ServletHttpRequest;
import io.micronaut.servlet.http.ParsedBodyHolder;
import io.micronaut.web.router.MethodBasedRouteInfo;
import io.micronaut.web.router.RouteAttributes;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Base class for all the versions of the Gateway events.
 *
 * @param <T> The body type
 * @param <REQ> The request event type
 * @param <RES> The response event type
 */
@Internal
@SuppressWarnings("java:S119") // More descriptive generics are better here
public abstract class ApiGatewayServletRequest<T, REQ, RES> implements MutableServletHttpRequest<REQ, T>, ServletExchange<REQ, RES>, FullHttpRequest<T>, ParsedBodyHolder<T>, ServerHttpRequest<T>,
    FormCapableHttpRequest<T>, DirectByteBodyAccess, AsyncRequestBodySource {

    private static final Set<Class<?>> RAW_BODY_TYPES = CollectionUtils.setOf(String.class, byte[].class, ByteBuffer.class, InputStream.class);
    private static final String SLASH = "/";

    protected ConversionService conversionService;
    protected final REQ requestEvent;
    private URI uri;
    private final HttpMethod httpMethod;
    private final Logger log;
    private Cookies cookies;
    private MutableConvertibleValues<Object> attributes;
    private Supplier<Optional<T>> body;
    private T parsedBody;
    private T overriddenBody;
    /**
     * Whether a filter set the body, even to {@code null}: the bytes of the event are then no longer the body.
     */
    private boolean bodySet;
    private final AtomicReference<MutableHttpHeaders> headers = new AtomicReference<>();
    private final AtomicReference<MutableHttpParameters> parameters = new AtomicReference<>();
    /**
     * Whether a filter changed the URI: the query parameters are then those of the new URI.
     */
    private boolean uriChanged;
    /**
     * The bytes of the event as one body, so that a read of them is seen by every reader, e.g. a filter and a route.
     */
    private final AtomicReference<ByteBody> byteBody = new AtomicReference<>();
    private AsyncRequestBodySource asyncRequestBodySource;
    private final ConcurrentLinkedQueue<Runnable> disposalResources = new ConcurrentLinkedQueue<>();

    private ByteArrayByteBuffer<T> servletByteBuffer;

    protected ApiGatewayServletRequest(
        ConversionService conversionService,
        REQ request,
        URI uri,
        HttpMethod httpMethod,
        Logger log,
        BodyBuilder bodyBuilder
    ) {
        this.conversionService = conversionService;
        this.requestEvent = request;
        this.uri = uri;
        this.httpMethod = httpMethod;
        this.log = log;
        this.body = SupplierUtil.memoizedNonEmpty(() -> {
            if (parsedBody == null && readsBodyAsynchronously()) {
                // the route reads the body itself, through an AsyncRequestBody: like on the Netty server, the
                // request has no decoded body
                return Optional.empty();
            }
            T built = parsedBody != null ? parsedBody :  (T) bodyBuilder.buildBody(this::getInputStream, this);
            return Optional.ofNullable(built);
        });
    }

    @Override
    public @NonNull ByteBody byteBody() {
        ByteBody local = byteBody.get();
        if (local == null) {
            synchronized (this) {
                local = byteBody.get();
                if (local == null) {
                    local = AvailableByteArrayBody.create(ByteArrayBufferFactory.INSTANCE, bodyBytesOrEmpty());
                    byteBody.set(local);
                }
            }
        }
        return local;
    }

    private byte[] bodyBytesOrEmpty() {
        try {
            return getBodyBytes();
        } catch (EmptyBodyException e) {
            return ArrayUtils.EMPTY_BYTE_ARRAY;
        }
    }

    @Override
    public @Nullable ByteBody byteBodyDirect() {
        // once a filter set the body, the bytes of the event are not its body
        return bodySet ? null : byteBody();
    }

    /**
     * @return The IP address of the client as the event gives it, or {@code null} if unknown
     * @since 5.2.0
     */
    protected @Nullable String getSourceIp() {
        return null;
    }

    @Override
    public InetSocketAddress getRemoteAddress() {
        String sourceIp = getSourceIp();
        if (StringUtils.isNotEmpty(sourceIp)) {
            try {
                // the address of the client that API Gateway saw, rather than none
                return new InetSocketAddress(InetAddress.ofLiteral(sourceIp), 0);
            } catch (IllegalArgumentException _) {
                if (log.isDebugEnabled()) {
                    log.debug("The source IP of the event is not an IP address: {}", sourceIp);
                }
            }
        }
        return MutableServletHttpRequest.super.getRemoteAddress();
    }

    /**
     * @return The HTTP method as the event spelled it, or {@code null} if unknown
     * @since 5.2.0
     */
    protected @Nullable String getNativeMethodName() {
        return null;
    }

    @Override
    public @NonNull String getMethodName() {
        // a method Micronaut does not know is CUSTOM, and the routes of such a method are matched by its name
        if (httpMethod == HttpMethod.CUSTOM) {
            String name = getNativeMethodName();
            if (name != null) {
                return name;
            }
        }
        return httpMethod.name();
    }

    @Override
    public boolean hasFormBody() {
        return !bodySet && getContentType().map(this::isFormSubmission).orElse(false);
    }

    @Override
    public Publisher<RawFormField> getRawFormFields() {
        if (!hasFormBody()) {
            throw new IllegalStateException("Not a form Content-Type. Please check hasFormBody() before calling this method.");
        }
        return getRawFormFields(byteBody().split(ByteBody.SplitBackpressureMode.FASTEST));
    }

    @Override
    public Publisher<RawFormField> getRawFormFields(ByteBody byteBody) {
        return formFields(byteBody, false);
    }

    @Override
    public Publisher<RawFormField> getEncodedFormFields(ByteBody byteBody) {
        return formFields(byteBody, true);
    }

    private Publisher<RawFormField> formFields(ByteBody byteBody, boolean encoded) {
        MediaType contentType = getContentType().orElse(null);
        if (bodySet || contentType == null || !isFormSubmission(contentType)) {
            if (byteBody instanceof CloseableByteBody closeable) {
                // the publisher owns the bytes
                closeable.close();
            }
            throw new IllegalStateException("Not a form Content-Type. Please check hasFormBody() before calling this method.");
        }
        return Mono.fromCompletionStage(byteBody::buffer)
            .flatMapMany(buffered -> {
                byte[] bytes;
                try (buffered) {
                    bytes = buffered.toByteArray();
                }
                return Flux.fromIterable(ApiGatewayFormDecoder.decode(contentType, bytes, getCharacterEncoding(), encoded));
            })
            .doOnDiscard(RawFormField.class, RawFormField::close);
    }

    @Override
    public void addDisposalResource(Runnable dispose) {
        disposalResources.add(Objects.requireNonNull(dispose, "Disposable resource cannot be null"));
    }

    /**
     * Runs the resources added for disposal, e.g. the uploads of a form, once the request was handled.
     */
    @Override
    public void close() {
        Runnable runnable;
        while ((runnable = disposalResources.poll()) != null) {
            try {
                runnable.run();
            } catch (RuntimeException e) {
                if (log.isDebugEnabled()) {
                    log.debug("Failed to release a resource of the request", e);
                }
            }
        }
    }

    /**
     * Sets what gives the {@link AsyncRequestBody} of this request, see {@link AsyncRequestBody#of(HttpRequest)}.
     *
     * @param asyncRequestBodySource The source, usually the server's
     * @since 5.2.0
     */
    public void setAsyncRequestBodySource(@Nullable AsyncRequestBodySource asyncRequestBodySource) {
        this.asyncRequestBodySource = asyncRequestBodySource;
    }

    @Override
    public @Nullable AsyncRequestBody asyncRequestBody(HttpRequest<?> request) {
        AsyncRequestBodySource source = asyncRequestBodySource;
        return source == null ? null : source.asyncRequestBody(request);
    }

    public abstract byte[] getBodyBytes() throws EmptyBodyException;

    /**
     * Given a path and the query params from the event, build a URI.
     *
     * @param path the request path
     * @param queryParameters the query parameters from the event
     * @param multiQueryParameters the multi-value query parameters from the event
     * @return the URI
     * @since 4.0.3
     */
    protected static URI buildUri(
        @Nullable String path,
        @Nullable Map<String, String> queryParameters,
        @Nullable Map<String, List<String>> multiQueryParameters
    ) {
        UriBuilder uriBuilder = UriBuilder.of(path == null ? SLASH : path);
        if (CollectionUtils.isNotEmpty(multiQueryParameters)) {
            multiQueryParameters.forEach((key, values) -> uriBuilder.queryParam(key, values.toArray()));
        } else if (CollectionUtils.isNotEmpty(queryParameters)) {
            queryParameters.forEach(uriBuilder::queryParam);
        }
        return uriBuilder.build();
    }

    protected static HttpMethod parseMethod(Supplier<String> httpMethodConsumer) {
        try {
            return HttpMethod.valueOf(httpMethodConsumer.get());
        } catch (IllegalArgumentException e) {
            return HttpMethod.CUSTOM;
        }
    }

    @Override
    public InputStream getInputStream() throws IOException {
        return servletByteBuffer != null ? servletByteBuffer.toInputStream() : new ByteArrayInputStream(getBodyBytes());
    }

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public ServletHttpRequest<REQ, ? super Object> getRequest() {
        return (ServletHttpRequest) this;
    }

    @Override
    public BufferedReader getReader() throws IOException {
        return new BufferedReader(new InputStreamReader(getInputStream(), getCharacterEncoding()));
    }

    @Override
    public REQ getNativeRequest() {
        return requestEvent;
    }

    @Override
    public HttpMethod getMethod() {
        return httpMethod;
    }

    @Override
    public URI getUri() {
        return uri;
    }

    @NonNull
    @Override
    public Cookies getCookies() {
        Cookies localCookies = this.cookies;
        if (localCookies == null) {
            synchronized (this) { // double check
                localCookies = this.cookies;
                if (localCookies == null) {
                    localCookies = new AwsCookies(getPath(), getHeaders(), conversionService);
                    this.cookies = localCookies;
                }
            }
        }
        return localCookies;
    }

    @Override
    public MutableConvertibleValues<Object> getAttributes() {
        MutableConvertibleValues<Object> localAttributes = this.attributes;
        if (localAttributes == null) {
            synchronized (this) { // double check
                localAttributes = this.attributes;
                if (localAttributes == null) {
                    localAttributes = new MutableConvertibleValuesMap<>();
                    this.attributes = localAttributes;
                }
            }
        }
        return localAttributes;
    }

    @NonNull
    @Override
    public Optional<T> getBody() {
        if (bodySet) {
            // the body a filter set, none if it cleared it
            return Optional.ofNullable(overriddenBody);
        }
        if (parsedBody != null) {
            // the body the body binder decoded for the route
            return Optional.of(parsedBody);
        }
        return this.body.get();
    }

    /**
     * Whether the matched route takes the body as an {@link AsyncRequestBody}, as a handler route that declares
     * a body does.
     */
    private boolean readsBodyAsynchronously() {
        return RouteAttributes.getRouteInfo(this)
            .filter(MethodBasedRouteInfo.class::isInstance)
            .map(route -> ((MethodBasedRouteInfo<?, ?>) route).isAsyncRequestBody())
            .orElse(false);
    }

    @NonNull
    @Override
    public <B> Optional<B> getBody(Argument<B> arg) {
        return getBody().map(t -> conversionService.convertRequired(t, arg));
    }

    /**
     *
     * @param contentType Content Type
     * @return returns true if the content type is either application/x-www-form-urlencoded or multipart/form-data
     */
    protected boolean isFormSubmission(MediaType contentType) {
        return MediaType.APPLICATION_FORM_URLENCODED_TYPE.matches(contentType) || MediaType.MULTIPART_FORM_DATA_TYPE.matches(contentType);
    }

    @Override
    public MutableHttpRequest<T> mutate() {
        // already mutable, and the changes of a filter stay in this request
        return this;
    }

    @Override
    public MutableHttpRequest<T> cookie(Cookie cookie) {
        return this;
    }

    @Override
    public MutableHttpRequest<T> uri(URI uri) {
        if (!Objects.equals(this.uri.getRawQuery(), uri.getRawQuery())) {
            // the query parameters are those of the new URI
            this.parameters.set(null);
            this.uriChanged = true;
        }
        this.uri = uri;
        return this;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <B> MutableHttpRequest<B> body(B body) {
        this.overriddenBody = (T) body;
        this.bodySet = true;
        return (MutableHttpRequest<B>) this;
    }

    /**
     * Parse the parameters from the body.
     * @param queryStringParameters Any query string parameters
     * @return The parameters
     */
    protected MapListOfStringAndMapStringMutableHttpParameters getParametersFromBody(Map<String, String> queryStringParameters) {
        Map<String, List<String>> bodyParameters = null;
        try {
            bodyParameters = new QueryStringDecoder(new String(getBodyBytes(), getCharacterEncoding()), false).parameters();
        } catch (IOException ex) {
            if (log.isDebugEnabled()) {
                log.debug("Error decoding form data: " + ex.getMessage(), ex);
            }
        }
        return new MapListOfStringAndMapStringMutableHttpParameters(conversionService, bodyParameters, queryStringParameters);
    }

    @Override
    public void setConversionService(ConversionService conversionService) {
        this.conversionService = conversionService;
    }

    @Override
    public void setParsedBody(T body) {
        this.parsedBody = body;
    }

    @Override
    public @Nullable ByteBuffer<?> contents() {
        try {
            if (servletByteBuffer == null) {
                this.servletByteBuffer = new ByteArrayByteBuffer<>(getInputStream().readAllBytes());
            }
            return servletByteBuffer;
        } catch (IOException e) {
            throw new IllegalStateException("Error getting all body contents", e);
        }
    }

    @Override
    public @Nullable ExecutionFlow<ByteBuffer<?>> bufferContents() {
        ByteBuffer<?> contents = contents();
        if (contents == null) {
            return null;
        }
        return ExecutionFlow.just(contents);
    }

    /**
     *
     * @param bodySupplier HTTP Request's Body Supplier
     * @param base64EncodedSupplier Whether the body is Base 64 encoded
     * @return body bytes
     * @throws EmptyBodyException if the body is empty
     */
    protected byte[] getBodyBytes(@NonNull Supplier<String> bodySupplier, @NonNull BooleanSupplier base64EncodedSupplier) throws EmptyBodyException {
        String requestBody = bodySupplier.get();
        if (StringUtils.isEmpty(requestBody)) {
            throw new EmptyBodyException();
        }
        return base64EncodedSupplier.getAsBoolean() ?
            Base64.getDecoder().decode(requestBody) : requestBody.getBytes(getCharacterEncoding());
    }

    @NonNull
    protected static List<String> splitCommaSeparatedValue(@Nullable String value) {
        if (value == null) {
            return Collections.emptyList();
        }
        return Arrays.asList(value.split(","));
    }

    @NonNull
    protected static Map<String, List<String>> transformCommaSeparatedValue(@Nullable Map<String, String> input) {
        if (input == null) {
            return Collections.emptyMap();
        }
        Map<String, List<String>> output = new HashMap<>();
        for (var entry: input.entrySet()) {
            output.put(entry.getKey(), splitCommaSeparatedValue(entry.getValue()));
        }
        return output;
    }

    /**
     *
     * @param queryStringParametersSupplier Query String parameters as a map with key string and value string
     * @param multiQueryStringParametersSupplier Query String parameters as a map with key string and value list of strings
     * @return Mutable HTTP parameters
     */
    @NonNull
    protected MutableHttpParameters getParameters(@NonNull Supplier<Map<String, String>> queryStringParametersSupplier,
                                                  @NonNull Supplier<Map<String, List<String>>> multiQueryStringParametersSupplier) {
        MutableHttpParameters local = parameters.get();
        if (local == null) {
            synchronized (this) {
                local = parameters.get();
                if (local == null) {
                    local = uriChanged
                        ? buildParameters(Collections::emptyMap, () -> new io.micronaut.http.uri.QueryStringDecoder(uri).parameters())
                        : buildParameters(queryStringParametersSupplier, multiQueryStringParametersSupplier);
                    parameters.set(local);
                }
            }
        }
        return local;
    }

    private MutableHttpParameters buildParameters(Supplier<Map<String, String>> queryStringParametersSupplier,
                                                  Supplier<Map<String, List<String>>> multiQueryStringParametersSupplier) {
        Map<String, List<String>> multi = multiQueryStringParametersSupplier.get();
        Map<String, String> single = queryStringParametersSupplier.get();
        MediaType mediaType = getContentType().orElse(MediaType.APPLICATION_JSON_TYPE);
        if (isFormSubmission(mediaType)) {
            return getParametersFromBody(MapCollapseUtils.collapse(MapCollapseUtils.collapse(multi, single)));
        } else {
            return new MapListOfStringAndMapStringMutableHttpParameters(conversionService, multi, single);
        }
    }

    /**
     *
     * @param singleHeaders Single value headers
     * @param multiValueHeaders Multi-value headers
     * @return The combined mutable headers
     */
    @NonNull
    protected MutableHttpHeaders getHeaders(@NonNull Supplier<Map<String, String>> singleHeaders, @NonNull Supplier<Map<String, List<String>>> multiValueHeaders) {
        MutableHttpHeaders local = headers.get();
        if (local == null) {
            synchronized (this) {
                local = headers.get();
                if (local == null) {
                    // built once, so that the changes of a filter are seen by the route
                    local = buildHeaders(singleHeaders, multiValueHeaders);
                    headers.set(local);
                }
            }
        }
        return local;
    }

    private MutableHttpHeaders buildHeaders(Supplier<Map<String, String>> singleHeaders, Supplier<Map<String, List<String>>> multiValueHeaders) {
        Map<String, List<String>> multi = multiValueHeaders.get();
        Map<String, List<String>> values = MapCollapseUtils.collapse(multi, singleHeaders.get());
        if (CollectionUtils.isNotEmpty(multi)) {
            return new MultiValueMutableHttpHeaders(values, conversionService);
        }
        return new CaseInsensitiveMutableHttpHeaders(values, conversionService);
    }

    public static final class EmptyBodyException extends IOException {
        public EmptyBodyException() {
            super("Empty body");
        }
    }
}
