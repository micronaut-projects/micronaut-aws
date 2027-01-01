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
import io.micronaut.core.convert.ArgumentConversionContext;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.convert.value.MutableConvertibleValues;
import io.micronaut.core.convert.value.MutableConvertibleValuesMap;
import io.micronaut.core.execution.ExecutionFlow;
import io.micronaut.core.io.buffer.ByteBuffer;
import io.micronaut.core.io.buffer.ReadBuffer;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.ArrayUtils;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.core.util.StringUtils;
import io.micronaut.core.util.SupplierUtil;
import io.micronaut.http.CaseInsensitiveMutableHttpHeaders;
import io.micronaut.http.FullHttpRequest;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpHeaders;
import io.micronaut.http.MutableHttpParameters;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.ServerHttpRequest;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.body.AsyncRequestBody;
import io.micronaut.http.body.AsyncRequestBodySource;
import io.micronaut.http.body.AvailableByteBody;
import io.micronaut.http.body.ByteBody;
import io.micronaut.http.body.ByteBodyFactory;
import io.micronaut.http.body.CloseableByteBody;
import io.micronaut.http.body.DirectByteBodyAccess;
import io.micronaut.http.body.InternalByteBody;
import io.micronaut.http.body.stream.BodySizeLimits;
import io.micronaut.http.exceptions.ContentLengthExceededException;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.http.form.FormCapableHttpRequest;
import io.micronaut.http.form.MultipartReader;
import io.micronaut.http.server.HttpServerConfiguration;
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
import reactor.core.publisher.Flux;
import org.slf4j.Logger;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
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
    private static final int MAX_MULTIPART_PARTS = 128;
    private static final int MAX_MULTIPART_HEADER_SIZE = 8192;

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
    private final AtomicReference<FormAwareParameters> parameters = new AtomicReference<>();
    /**
     * Whether a filter changed the URI: the query parameters are then those of the new URI.
     */
    private boolean uriChanged;
    /**
     * The bytes of the event as one body, so that a read of them is seen by every reader, e.g. a filter and a route.
     */
    private final AtomicReference<ByteBody> byteBody = new AtomicReference<>();
    private AsyncRequestBodySource asyncRequestBodySource;
    private BodySizeLimits bodySizeLimits = BodySizeLimits.UNLIMITED;
    private MultipartReader.Limits multipartLimits = MultipartReader.Limits.UNLIMITED;
    /**
     * The text fields of the form body last decoded for the parameters, for the media type and the charset of the form
     * they were decoded in, so that the parameters of a view decode the form only once, see
     * {@link #getParametersFromBody(Map)}.
     */
    private final AtomicReference<DecodedForm> decodedForm = new AtomicReference<>();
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
                    // the bytes of the event are all there, but like on the Netty server, a body larger than the
                    // buffer limit can only be streamed, a read of the whole body in memory fails
                    ByteBodyFactory factory = byteBodyFactory();
                    local = factory.createChecked(bodySizeLimits, factory.readBufferFactory().adapt(bodyBytesOrEmpty()));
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
     * Sets the limits of the server for the body of this request, see {@code ServletHttpHandler#bodySizeLimits()}: a
     * body larger than the buffer limit cannot be read in memory as a whole, e.g. to bind a body argument.
     *
     * @param bodySizeLimits The limits
     * @since 5.2.0
     */
    public void setBodySizeLimits(BodySizeLimits bodySizeLimits) {
        this.bodySizeLimits = Objects.requireNonNull(bodySizeLimits, "Body size limits cannot be null");
        this.decodedForm.set(null);
    }

    /**
     * Sets the limits of the server for a multipart form body of this request, see
     * {@link #multipartLimits(HttpServerConfiguration)}: a form that exceeds them is refused as it is read. Its
     * maximum number of parts is also the maximum number of fields of a URL-encoded form body.
     *
     * @param multipartLimits The limits
     * @since 5.2.0
     */
    public void setMultipartLimits(MultipartReader.Limits multipartLimits) {
        this.multipartLimits = Objects.requireNonNull(multipartLimits, "Multipart limits cannot be null");
        this.decodedForm.set(null);
    }

    /**
     * The limits of a multipart form body from the configuration of the server, like on the Netty server: at most
     * {@value #MAX_MULTIPART_PARTS} parts (the default {@code micronaut.server.netty.form-max-fields}), at most
     * {@value #MAX_MULTIPART_HEADER_SIZE} bytes of headers per part (the default
     * {@code micronaut.server.netty.max-header-size}), parts no larger than {@code micronaut.server.multipart.max-file-size}
     * or {@code micronaut.server.max-request-buffer-size}, whichever is larger, since the binders hold a file to the
     * former and a field to the latter, and a form no larger than {@code micronaut.server.max-request-size}.
     *
     * @param configuration The configuration of the server, {@code null} for the defaults
     * @return The limits
     * @since 5.2.0
     */
    public static MultipartReader.Limits multipartLimits(@Nullable HttpServerConfiguration configuration) {
        long maxFileSize = configuration == null ? HttpServerConfiguration.MultipartConfiguration.DEFAULT_MAX_FILE_SIZE : configuration.getMultipart().getMaxFileSize();
        long maxBufferSize = configuration == null ? HttpServerConfiguration.DEFAULT_MAX_REQUEST_BUFFER_SIZE : configuration.getMaxRequestBufferSize();
        long maxRequestSize = configuration == null ? HttpServerConfiguration.DEFAULT_MAX_REQUEST_SIZE : configuration.getMaxRequestSize();
        return new MultipartReader.Limits(MAX_MULTIPART_PARTS, MAX_MULTIPART_HEADER_SIZE, Math.max(maxFileSize, maxBufferSize), maxRequestSize);
    }

    /**
     * The API Gateway request a request is, or is the mutable view of, see {@link #mutate()}: its event is the one
     * Lambda received, which a filter cannot change, e.g. for the claims of its authorizer.
     *
     * @param request A request
     * @return The API Gateway request ({@link ApiGatewayServletRequest}), or {@code null} if the request is neither an API
     * Gateway request nor a view of one
     * @since 5.2.0
     */
    @Internal
    public static @Nullable Object unwrap(@NonNull HttpRequest<?> request) {
        if (request instanceof ApiGatewayServletRequest<?, ?, ?> apiGatewayRequest) {
            return apiGatewayRequest;
        }
        if (request instanceof ApiGatewayServletRequest<?, ?, ?>.MutableView view) {
            return view.request();
        }
        return null;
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
            // the publisher owns the bytes
            release(byteBody);
            throw new IllegalStateException("Not a form Content-Type. Please check hasFormBody() before calling this method.");
        }
        Publisher<RawFormField> invalid = invalidBoundary(byteBody, contentType);
        if (invalid != null) {
            return invalid;
        }
        // the bytes are read without holding them rather than buffered: like on the Netty server, the buffer limit
        // applies to each field the form binders keep, not to the whole form
        Publisher<ReadBuffer> buffers = InternalByteBody.toUnbufferedReadBufferPublisher(byteBody);
        Charset charset = getCharacterEncoding();
        if (!MediaType.MULTIPART_FORM_DATA_TYPE.matches(contentType)) {
            // each field is decoded once it is read, and only the bytes of that field are held
            return ApiGatewayFormDecoder.urlEncoded(buffers, charset, encoded, urlEncodedLimits());
        }
        // each part is read once the bytes up to its end are read, and held to the limits of the server
        return ApiGatewayFormDecoder.multipart(buffers, contentType, multipartLimits);
    }

    /**
     * @param byteBody    The bytes to read the fields from, which the publisher would own
     * @param contentType The content type of the form
     * @return The failure of a multipart form without a valid boundary, once the bytes are released, else
     * {@code null}
     */
    private static @Nullable Publisher<RawFormField> invalidBoundary(ByteBody byteBody, MediaType contentType) {
        if (!MediaType.MULTIPART_FORM_DATA_TYPE.matches(contentType) || ApiGatewayFormDecoder.MultipartDecoder.hasValidBoundary(contentType)) {
            return null;
        }
        // no publisher reads the bytes
        release(byteBody);
        return ApiGatewayFormDecoder.multipart(Flux.empty(), contentType, MultipartReader.Limits.UNLIMITED);
    }

    /**
     * Releases the bytes given to read the fields of a form from, which the publisher would own, when there is no
     * publisher to read them.
     *
     * @param byteBody The bytes
     */
    private static void release(ByteBody byteBody) {
        if (byteBody instanceof CloseableByteBody closeable) {
            closeable.close();
        } else {
            // claimed, so that no one else reads them
            byteBody.move().close();
        }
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

    @NonNull
    @Override
    public <B> Optional<B> getBody(ArgumentConversionContext<B> conversionContext) {
        return getBody().flatMap(t -> conversionService.convert(t, conversionContext));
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
        // a new request: what changes in it does not change this request, see HttpRequest#mutate()
        return new MutableView(null);
    }

    @Override
    public MutableHttpRequest<T> cookie(Cookie cookie) {
        return this;
    }

    @Override
    public MutableHttpRequest<T> uri(URI uri) {
        if (!Objects.equals(this.uri == null ? null : this.uri.getRawQuery(), uri.getRawQuery())) {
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
     * @return The limits of a URL-encoded form body, like on the Netty server: at most as many fields as a multipart
     * form has parts, see {@link #setMultipartLimits(MultipartReader.Limits)}, and fields no larger than the buffer
     * limit, which the form binders hold each field to
     */
    private ApiGatewayFormDecoder.UrlEncodedLimits urlEncodedLimits() {
        return new ApiGatewayFormDecoder.UrlEncodedLimits(multipartLimits.maxParts(), bodySizeLimits.maxBufferSize());
    }

    /**
     * Parse the parameters from the body: the fields of a URL-encoded form, or the parts of a multipart form that
     * are not files, decoded like the fields the form binders read, and held to the same limits.
     *
     * @param queryStringParameters Any query string parameters
     * @return The parameters
     * @throws io.micronaut.http.exceptions.HttpStatusException for a malformed form, a bad request
     * @throws ContentLengthExceededException for a form that exceeds the limits of the server
     */
    protected MapListOfStringAndMapStringMutableHttpParameters getParametersFromBody(Map<String, String> queryStringParameters) {
        Map<String, List<String>> bodyParameters = null;
        MediaType contentType = getContentType().orElse(null);
        if (contentType != null) {
            try {
                Charset charset = getCharacterEncoding();
                String formType = contentType + ";" + charset.name();
                DecodedForm decoded = decodedForm.get();
                if (decoded != null && decoded.formType().equals(formType)) {
                    // the form the parameters of the request or of a view decoded, within the same limits
                    return new MapListOfStringAndMapStringMutableHttpParameters(conversionService, decoded.mutableFields(), queryStringParameters);
                }
                byte[] bodyBytes = getBodyBytes();
                if (bodyBytes.length > bodySizeLimits.maxBodySize()) {
                    // like the bytes the form binders read
                    throw new ContentLengthExceededException(bodySizeLimits.maxBodySize(), bodyBytes.length);
                }
                List<RawFormField> fields;
                if (MediaType.MULTIPART_FORM_DATA_TYPE.matches(contentType)) {
                    fields = ApiGatewayFormDecoder.multipart(bodyBytes, contentType, multipartLimits);
                } else if (MediaType.APPLICATION_FORM_URLENCODED_TYPE.matches(contentType)) {
                    // unlike in a query, a '#' or a ';' is part of a value
                    fields = ApiGatewayFormDecoder.urlEncoded(bodyBytes, charset, false, urlEncodedLimits());
                } else {
                    // another form content type of a subclass, see #isFormSubmission(MediaType)
                    return new MapListOfStringAndMapStringMutableHttpParameters(conversionService,
                        new QueryStringDecoder(new String(bodyBytes, charset), false).parameters(), queryStringParameters);
                }
                DecodedForm form = new DecodedForm(formType, formParameters(fields, charset));
                decodedForm.set(form);
                bodyParameters = form.mutableFields();
            } catch (IOException ex) {
                if (log.isDebugEnabled()) {
                    log.debug("Error decoding form data: " + ex.getMessage(), ex);
                }
            }
        }
        return new MapListOfStringAndMapStringMutableHttpParameters(conversionService, bodyParameters, queryStringParameters);
    }

    /**
     * @param fields  The fields of a form, closed here
     * @param charset The charset of the form
     * @return The values of the fields that are not files, by name
     */
    private static Map<String, List<String>> formParameters(List<RawFormField> fields, Charset charset) {
        Map<String, List<String>> formParameters = new LinkedHashMap<>();
        for (int i = 0; i < fields.size(); i++) {
            RawFormField field = fields.get(i);
            try (field) {
                if (field.metadata().fileName() == null) {
                    // like the form binders, in the charset of a part, else in the charset of the form
                    Charset fieldCharset = partCharset(field.metadata().mediaType(), charset);
                    formParameters.computeIfAbsent(field.metadata().name(), name -> new ArrayList<>())
                        .add(((AvailableByteBody) field.byteBody()).toString(fieldCharset));
                }
            } catch (RuntimeException e) {
                // the fields not read yet
                fields.subList(i + 1, fields.size()).forEach(RawFormField::close);
                throw e;
            }
        }
        return formParameters;
    }

    /**
     * @param partType The content type of a part of a multipart form, if it has one
     * @param charset  The charset of the form
     * @return The charset of the part, else the charset of the form
     * @throws HttpStatusException for a charset of the part that is not supported, a bad request
     */
    private static Charset partCharset(@Nullable MediaType partType, Charset charset) {
        if (partType == null) {
            return charset;
        }
        try {
            return partType.getCharset().orElse(charset);
        } catch (IllegalArgumentException e) {
            // an unsupported or illegal charset name, given by the client
            HttpStatusException badRequest = new HttpStatusException(HttpStatus.BAD_REQUEST, "Unsupported charset of a form part");
            badRequest.initCause(e);
            throw badRequest;
        }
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
        return cachedParameters(parameters, Collections.emptyMap(), this::hasFormBody, withForm -> uriChanged
            ? buildParameters(Collections::emptyMap, () -> new io.micronaut.http.uri.QueryStringDecoder(uri).parameters(), withForm)
            : buildParameters(queryStringParametersSupplier, multiQueryStringParametersSupplier, withForm));
    }

    /**
     * The parameters in the cache, created once with the given builder.
     *
     * @param cache   The cache
     * @param added   The parameters added before, e.g. to the view a view was made of
     * @param formBody Whether the request or the view has a form body, whose fields are then parameters
     * @param builder Builds the parameters of the URI and, if they are parameters, the fields of the form body
     */
    private FormAwareParameters cachedParameters(AtomicReference<FormAwareParameters> cache,
                                                 Map<String, List<String>> added,
                                                 BooleanSupplier formBody,
                                                 Function<Boolean, MutableHttpParameters> builder) {
        FormAwareParameters local = cache.get();
        if (local == null) {
            synchronized (this) {
                local = cache.get();
                if (local == null) {
                    local = new FormAwareParameters(formBody, builder, added);
                    cache.set(local);
                }
            }
        }
        return local;
    }

    /**
     * @param first  Parameters
     * @param second Other parameters
     * @return A copy of the first parameters followed by the second, the values of a name of both in that order
     */
    private static Map<String, List<String>> merge(Map<String, List<String>> first, Map<String, List<String>> second) {
        Map<String, List<String>> merged = new LinkedHashMap<>();
        first.forEach((name, values) -> merged.put(name, new ArrayList<>(values)));
        second.forEach((name, values) -> merged.computeIfAbsent(name, k -> new ArrayList<>()).addAll(values));
        return merged;
    }

    private MutableHttpParameters buildParameters(Supplier<Map<String, String>> queryStringParametersSupplier,
                                                  Supplier<Map<String, List<String>>> multiQueryStringParametersSupplier,
                                                  boolean withForm) {
        Map<String, List<String>> multi = multiQueryStringParametersSupplier.get();
        Map<String, String> single = queryStringParametersSupplier.get();
        if (withForm) {
            return getParametersFromBody(MapCollapseUtils.collapse(MapCollapseUtils.collapse(multi, single)));
        } else {
            return createQueryParameters(single, multi);
        }
    }

    /**
     * Creates the parameters of the query, which the request keeps for its lifetime, so that the parameters a filter
     * adds are seen by the route. Adding a value to a name adds it to the values it has.
     *
     * @param single The query parameters with a single value
     * @param multi  The query parameters with a list of values
     * @return The mutable parameters of the query
     */
    @NonNull
    protected MutableHttpParameters createQueryParameters(@NonNull Map<String, String> single, @NonNull Map<String, List<String>> multi) {
        return new MapListOfStringAndMapStringMutableHttpParameters(conversionService, multi, single);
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

    /**
     * The text fields of a form body as the parameters decoded them.
     *
     * @param formType The media type of the form with its charset
     * @param fields   The values of the fields that are not files, by name
     */
    private record DecodedForm(String formType, Map<String, List<String>> fields) {

        private DecodedForm {
            Map<String, List<String>> copy = new LinkedHashMap<>();
            fields.forEach((name, values) -> copy.put(name, List.copyOf(values)));
            fields = Collections.unmodifiableMap(copy);
        }

        /**
         * @return A copy of the fields, which the parameters built of them may change
         */
        private Map<String, List<String>> mutableFields() {
            Map<String, List<String>> copy = new LinkedHashMap<>();
            fields.forEach((name, values) -> copy.put(name, new ArrayList<>(values)));
            return copy;
        }
    }

    /**
     * The parameters of a request or of a view: those of the URI, the fields of the form body while the Content-Type
     * is a form one, and the parameters added to them. The parameters of the URI and of the form are built again once
     * the fields of the form body are no longer parameters, or now are, or are decoded otherwise, because a filter
     * changed the Content-Type, e.g. its charset, and the parameters added are added to them again.
     */
    private final class FormAwareParameters implements MutableHttpParameters {

        private final BooleanSupplier formBody;
        private final Function<Boolean, MutableHttpParameters> builder;
        private final Map<String, List<String>> added = new LinkedHashMap<>();
        private @Nullable MutableHttpParameters current;
        /**
         * The Content-Type and the charset the fields of the form body were decoded with, {@code null} if they are not
         * parameters.
         */
        private @Nullable String formType;
        private @Nullable ConversionService parametersConversionService;

        /**
         * @param formBody Whether the request or the view has a form body, e.g. none once a filter set the body
         * @param builder Builds the parameters of the URI and, if they are parameters, the fields of the form body
         * @param added   The parameters added before
         */
        private FormAwareParameters(BooleanSupplier formBody, Function<Boolean, MutableHttpParameters> builder, Map<String, List<String>> added) {
            this.formBody = formBody;
            this.builder = builder;
            added.forEach((name, values) -> this.added.put(name, new ArrayList<>(values)));
        }

        /**
         * @return A copy of the parameters of the URI, as they are built now, without the fields of the form body or
         * the parameters added
         */
        private Map<String, List<String>> uriParameters() {
            MutableHttpParameters uriParameters = builder.apply(false);
            Map<String, List<String>> copy = new LinkedHashMap<>();
            for (String name : uriParameters.names()) {
                copy.put(name, List.copyOf(uriParameters.getAll(name)));
            }
            return copy;
        }

        /**
         * Builds the parameters again once they are read, e.g. from another URI, with the given parameters added
         * before those added so far, and the conversion service set.
         *
         * @param before The parameters to add first
         */
        private synchronized void rebuildWith(Map<String, List<String>> before) {
            Map<String, List<String>> merged = merge(before, added);
            added.clear();
            added.putAll(merged);
            current = null;
        }

        /**
         * Builds the parameters again once they are read, e.g. from a URI with another query, without the parameters
         * added so far, and with the conversion service set.
         */
        private synchronized void rebuildWithoutAdded() {
            added.clear();
            current = null;
        }

        /**
         * @return A copy of the parameters added, e.g. for a view of the view these are the parameters of
         */
        private synchronized Map<String, List<String>> added() {
            Map<String, List<String>> copy = new LinkedHashMap<>();
            added.forEach((name, values) -> copy.put(name, List.copyOf(values)));
            return copy;
        }

        private synchronized MutableHttpParameters current() {
            MediaType contentType = getContentType().orElse(null);
            // the fields of the body only while it is the form of the event, not once a filter set the body
            boolean form = contentType != null && formBody.getAsBoolean();
            // the fields depend on the media type of the form, e.g. its boundary, and on its charset
            String type = form ? contentType + ";" + getCharacterEncoding().name() : null;
            MutableHttpParameters local = current;
            if (local == null || !Objects.equals(type, formType)) {
                local = builder.apply(form);
                for (Map.Entry<String, List<String>> entry : added.entrySet()) {
                    local.add(entry.getKey(), List.copyOf(entry.getValue()));
                }
                if (parametersConversionService != null) {
                    local.setConversionService(parametersConversionService);
                }
                current = local;
                formType = type;
            }
            return local;
        }

        @Override
        public synchronized MutableHttpParameters add(CharSequence name, List<CharSequence> values) {
            current().add(name, values);
            List<String> addedValues = added.computeIfAbsent(name.toString(), k -> new ArrayList<>());
            for (CharSequence value : values) {
                addedValues.add(value.toString());
            }
            return this;
        }

        @Override
        public synchronized void setConversionService(ConversionService conversionService) {
            this.parametersConversionService = conversionService;
            if (current != null) {
                current.setConversionService(conversionService);
            }
        }

        @Override
        public List<String> getAll(CharSequence name) {
            return current().getAll(name);
        }

        @Override
        public @Nullable String get(CharSequence name) {
            return current().get(name);
        }

        @Override
        public Set<String> names() {
            return current().names();
        }

        @Override
        public Collection<List<String>> values() {
            return current().values();
        }

        @Override
        public <V> Optional<V> get(CharSequence name, ArgumentConversionContext<V> conversionContext) {
            return current().get(name, conversionContext);
        }
    }

    /**
     * The mutable view of this request, see {@link #mutate()}: like the mutable view of a Netty request, it shares the
     * headers and the attributes of the request, and has its own URI, parameters and body object. The bytes of the
     * body are those of the request until the body of the view is set, even to {@code null}.
     */
    final class MutableView implements MutableHttpRequest<T>, ServerHttpRequest<T>, FormCapableHttpRequest<T>,
        DirectByteBodyAccess, AsyncRequestBodySource, ParsedBodyHolder<T> {

        private @Nullable URI viewUri;
        private @Nullable Object viewBody;
        private boolean viewBodySet;
        /**
         * The conversion service set on this view, {@code null} while it is that of the request.
         */
        private @Nullable ConversionService viewConversionService;
        private final AtomicReference<FormAwareParameters> viewParameters = new AtomicReference<>();
        /**
         * The parameters added before the parameters of this view were built, which this view has too: those added
         * to the view it was made of, and once it took a URI of its own with the same query, those added to the
         * request and to this view until then.
         */
        private Map<String, List<String>> inheritedParameters = Collections.emptyMap();
        /**
         * The parameters of the query of the request as the request built them when this view took a URI of its own
         * with the same query, e.g. with the values of an API Gateway event that its URI does not tell apart, else
         * {@code null}: the parameters of the URI of this view are then those its query is decoded to.
         */
        private @Nullable Map<String, List<String>> viewQueryParameters;

        /**
         * @param view The view whose changes this view keeps, {@code null} for a view of the request
         */
        private MutableView(@Nullable MutableView view) {
            if (view != null) {
                this.viewUri = view.viewUri;
                this.viewBody = view.viewBody;
                this.viewBodySet = view.viewBodySet;
                this.viewQueryParameters = view.viewQueryParameters;
                // a copy, so that a change of the parameters of one view does not change the other
                this.inheritedParameters = view.addedParameters();
                this.viewConversionService = view.viewConversionService;
                if (viewConversionService != null) {
                    parameters().setConversionService(viewConversionService);
                }
            }
        }

        /**
         * @return A copy of the parameters added to this view, those it inherited included
         */
        private Map<String, List<String>> addedParameters() {
            FormAwareParameters local = viewParameters.get();
            return local == null ? inheritedParameters : local.added();
        }

        /**
         * @return The request this is the mutable view of
         */
        ApiGatewayServletRequest<T, REQ, RES> request() {
            return ApiGatewayServletRequest.this;
        }

        @Override
        public MutableHttpRequest<T> cookie(Cookie cookie) {
            return this;
        }

        @Override
        public MutableHttpRequest<T> uri(URI uri) {
            if (!Objects.equals(getUri().getRawQuery(), uri.getRawQuery())) {
                // the query parameters are those of the new URI, with the conversion service set on them
                FormAwareParameters local = viewParameters.get();
                if (local != null) {
                    local.rebuildWithoutAdded();
                }
                inheritedParameters = Collections.emptyMap();
                viewQueryParameters = null;
            } else if (viewUri == null) {
                // from now on, the parameters are those of the URI of the view, whatever the request becomes: those of
                // the query as the request built them, with the parameters added so far to the request, which the view
                // had, and to the view
                ApiGatewayServletRequest.this.getParameters();
                Map<String, List<String>> requestAdded = Collections.emptyMap();
                FormAwareParameters requestParameters = ApiGatewayServletRequest.this.parameters.get();
                if (requestParameters != null) {
                    viewQueryParameters = requestParameters.uriParameters();
                    requestAdded = requestParameters.added();
                }
                FormAwareParameters local = viewParameters.get();
                if (local == null) {
                    inheritedParameters = merge(requestAdded, inheritedParameters);
                } else {
                    // built again from the URI of the view, with the conversion service set on them
                    local.rebuildWith(requestAdded);
                }
            }
            this.viewUri = uri;
            return this;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <B> MutableHttpRequest<B> body(@Nullable B body) {
            this.viewBody = body;
            this.viewBodySet = true;
            return (MutableHttpRequest<B>) this;
        }

        @Override
        public void setParsedBody(T body) {
            // the body decoded for the route from the bytes of the request, which are not the body of the view once a
            // filter set or cleared it
            if (!viewBodySet) {
                ApiGatewayServletRequest.this.setParsedBody(body);
            }
        }

        @Override
        public MutableHttpHeaders getHeaders() {
            return ApiGatewayServletRequest.this.getHeaders();
        }

        @Override
        public MutableConvertibleValues<Object> getAttributes() {
            return ApiGatewayServletRequest.this.getAttributes();
        }

        @Override
        @SuppressWarnings("unchecked")
        public Optional<T> getBody() {
            if (viewBodySet) {
                // the body set in the view, none if it was cleared
                return Optional.ofNullable((T) viewBody);
            }
            return ApiGatewayServletRequest.this.getBody();
        }

        @Override
        public <B> Optional<B> getBody(Argument<B> arg) {
            // as the request does, a body that cannot be converted is an error rather than no body
            return getBody().map(t -> bodyConversionService().convertRequired(t, arg));
        }

        @Override
        public <B> Optional<B> getBody(ArgumentConversionContext<B> conversionContext) {
            return getBody().flatMap(t -> bodyConversionService().convert(t, conversionContext));
        }

        private ConversionService bodyConversionService() {
            ConversionService own = viewConversionService;
            return own != null ? own : conversionService;
        }

        @Override
        public Cookies getCookies() {
            return ApiGatewayServletRequest.this.getCookies();
        }

        @Override
        public MutableHttpParameters getParameters() {
            if (viewUri == null) {
                // the view takes the URI of the request with its parameters, so that the URI and the parameters of
                // the view stay those of the same query whatever the request becomes, and a change of them stays in
                // the view
                uri(ApiGatewayServletRequest.this.getUri());
            }
            return parameters();
        }

        /**
         * @return The parameters of the view, without the view taking the URI of the request: built only once read
         */
        private FormAwareParameters parameters() {
            return cachedParameters(viewParameters, inheritedParameters, this::hasFormBody, withForm -> {
                URI own = viewUri != null ? viewUri : ApiGatewayServletRequest.this.getUri();
                Map<String, List<String>> query = viewQueryParameters;
                return buildParameters(Collections::emptyMap,
                    () -> query != null ? query : new io.micronaut.http.uri.QueryStringDecoder(own).parameters(), withForm);
            });
        }

        @Override
        public void setConversionService(ConversionService conversionService) {
            this.viewConversionService = conversionService;
            // kept by the parameters, which are built only once read, for whenever they are
            parameters().setConversionService(conversionService);
        }

        @Override
        public HttpMethod getMethod() {
            return ApiGatewayServletRequest.this.getMethod();
        }

        @Override
        public String getMethodName() {
            return ApiGatewayServletRequest.this.getMethodName();
        }

        @Override
        public URI getUri() {
            URI changed = viewUri;
            return changed == null ? ApiGatewayServletRequest.this.getUri() : changed;
        }

        @Override
        public MutableHttpRequest<T> mutate() {
            return new MutableView(this);
        }

        // the connection is the connection of the request, whatever the URI of the view

        @Override
        public InetSocketAddress getRemoteAddress() {
            return ApiGatewayServletRequest.this.getRemoteAddress();
        }

        @Override
        public InetSocketAddress getServerAddress() {
            return ApiGatewayServletRequest.this.getServerAddress();
        }

        @Override
        public @Nullable String getServerName() {
            return ApiGatewayServletRequest.this.getServerName();
        }

        @Override
        public boolean isSecure() {
            return ApiGatewayServletRequest.this.isSecure();
        }

        @Override
        public io.micronaut.http.HttpVersion getHttpVersion() {
            return ApiGatewayServletRequest.this.getHttpVersion();
        }

        @Override
        public ByteBody byteBody() {
            // the bytes of the request, which the route reads unless the body of the view was set
            return ApiGatewayServletRequest.this.byteBody();
        }

        @Override
        public @Nullable ByteBody byteBodyDirect() {
            return viewBodySet ? null : ApiGatewayServletRequest.this.byteBodyDirect();
        }

        @Override
        public ByteBodyFactory byteBodyFactory() {
            return ApiGatewayServletRequest.this.byteBodyFactory();
        }

        @Override
        public boolean hasFormBody() {
            return !viewBodySet && ApiGatewayServletRequest.this.hasFormBody();
        }

        @Override
        public Publisher<RawFormField> getRawFormFields() {
            checkBodyNotSet(null);
            return ApiGatewayServletRequest.this.getRawFormFields();
        }

        @Override
        public Publisher<RawFormField> getRawFormFields(ByteBody byteBody) {
            checkBodyNotSet(byteBody);
            return ApiGatewayServletRequest.this.getRawFormFields(byteBody);
        }

        @Override
        public Publisher<RawFormField> getEncodedFormFields(ByteBody byteBody) {
            checkBodyNotSet(byteBody);
            return ApiGatewayServletRequest.this.getEncodedFormFields(byteBody);
        }

        /**
         * @param byteBody The bytes to read the fields from, which the publisher would own, {@code null} for the bytes
         *                 of the request
         */
        private void checkBodyNotSet(@Nullable ByteBody byteBody) {
            if (viewBodySet) {
                if (byteBody != null) {
                    // no publisher owns the bytes, as when the request refuses them
                    release(byteBody);
                }
                throw new IllegalStateException("The body of the request was set: it has no form fields to read");
            }
        }

        @Override
        public void addDisposalResource(Runnable dispose) {
            ApiGatewayServletRequest.this.addDisposalResource(dispose);
        }

        @Override
        public @Nullable AsyncRequestBody asyncRequestBody(HttpRequest<?> request) {
            return ApiGatewayServletRequest.this.asyncRequestBody(request);
        }
    }

    public static final class EmptyBodyException extends IOException {
        public EmptyBodyException() {
            super("Empty body");
        }
    }
}
