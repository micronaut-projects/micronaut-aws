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
package io.micronaut.function.aws.proxy.payload2;

import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPResponse;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.NonNull;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.core.util.StringUtils;
import io.micronaut.function.aws.proxy.ApiGatewayServletRequest;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.MutableHttpHeaders;
import io.micronaut.http.MutableHttpParameters;
import io.micronaut.http.simple.SimpleHttpParameters;
import io.micronaut.http.uri.QueryStringDecoder;
import io.micronaut.servlet.http.BodyBuilder;
import io.micronaut.servlet.http.ServletHttpRequest;
import io.micronaut.servlet.http.ServletHttpResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Implementation of {@link ServletHttpRequest} for AWS API Gateway Proxy.
 * Uses comma separated header values instead of "multiValueHeaders". And puts cookies in "cookies"
 * instead of as "Set-Cookie" headers.
 * @see <a href="https://docs.aws.amazon.com/apigateway/latest/developerguide/http-api-develop-integrations-lambda.html#http-api-develop-integrations-lambda.proxy-format">
 *     Create AWS Lambda proxy integrations for HTTP APIs in API Gateway
 *     </a>
 *
 * @param <B> The body type
 * @author Tim Yates
 * @since 4.0.0
 */
@Internal
public final class APIGatewayV2HTTPEventServletRequest<B> extends ApiGatewayServletRequest<B, APIGatewayV2HTTPEvent, APIGatewayV2HTTPResponse> {

    private static final Logger LOG = LoggerFactory.getLogger(APIGatewayV2HTTPEventServletRequest.class);

    private final APIGatewayV2HTTPResponseServletResponse<Object> response;

    public APIGatewayV2HTTPEventServletRequest(
        APIGatewayV2HTTPEvent requestEvent,
        APIGatewayV2HTTPResponseServletResponse<Object> response,
        ConversionService conversionService,
        BodyBuilder bodyBuilder
    ) {
        super(
            conversionService,
            requestEvent,
            // We'll set the URI in a moment once we have the character encoding available
            null,
            parseMethod(() -> requestEvent.getRequestContext().getHttp().getMethod()),
            LOG,
            bodyBuilder
        );
        this.uri(ApiGatewayServletRequest.buildUri(
            requestEvent.getRequestContext().getHttp().getPath(),
            Collections.emptyMap(),
            buildMultiQueryParameters(requestEvent, getCharacterEncoding())
        ));
        this.response = response;
    }

    private static Map<String, List<String>> buildMultiQueryParameters(
        APIGatewayV2HTTPEvent requestEvent, Charset charset
    ) {
        // We're NOT going to use requestEvent.getQueryStringParameters() because AWS API Gateway V2
        // provides a parameter value of e.g. "value1,value2,value3" when the "rawQueryString" is
        // "parameter1=value1%2Cvalue2&parameter1=value3". In that case, we expect to have two
        // values, not three, where the first value is "value1,value2" and the second value is
        // "value3". However, if the "rawQueryString" is "parameter1=value1%2Cvalue2", the default
        // Micronaut behavior is to treat that as two strings, using the comma as a delimiter.
        String rawQueryString = requestEvent.getRawQueryString();
        if (rawQueryString == null) {
            // API Gateway always provides "rawQueryString", but other callers, such as the test server, may not
            return transformCommaSeparatedValue(requestEvent.getQueryStringParameters());
        }
        return decodeRawQuery(rawQueryString, charset);
    }

    private static Map<String, List<String>> decodeRawQuery(@Nullable String rawQuery, Charset charset) {
        return StringUtils.isEmpty(rawQuery)
            ? Collections.emptyMap()
            : new QueryStringDecoder(rawQuery, charset, false).parameters();
    }

    @Override
    protected @Nullable String getSourceIp() {
        APIGatewayV2HTTPEvent.RequestContext context = requestEvent.getRequestContext();
        return context == null || context.getHttp() == null ? null : context.getHttp().getSourceIp();
    }

    @Override
    protected @Nullable String getNativeMethodName() {
        return requestEvent.getRequestContext() == null || requestEvent.getRequestContext().getHttp() == null ? null : requestEvent.getRequestContext().getHttp().getMethod();
    }

    @Override
    public byte[] getBodyBytes() throws EmptyBodyException {
        return getBodyBytes(requestEvent::getBody, requestEvent::getIsBase64Encoded);
    }

    @Override
    public MutableHttpHeaders getHeaders() {
        return getHeaders(requestEvent::getHeaders, this::getCookieHeaders);
    }

    @Override
    public MutableHttpParameters getParameters() {
        return getParameters(
            Collections::emptyMap,
            // The query of the current URI, not of the event, since a filter may have changed the URI
            () -> decodeRawQuery(getUri().getRawQuery(), getCharacterEncoding())
        );
    }

    /**
     * Unlike the base class, a query parameter value with a comma is converted to a list on a comma delimiter.
     * The base class keeps the parameters for the lifetime of the request, so that the parameters a filter adds are
     * seen by the route.
     *
     * @param single The query parameters with a single value
     * @param multi The query parameters with a list of values
     * @return Mutable HTTP parameters
     */
    @Override
    @NonNull
    protected MutableHttpParameters createQueryParameters(
        @NonNull Map<String, String> single,
        @NonNull Map<String, List<String>> multi
    ) {
        return QueryParameters.of(multi, conversionService);
    }

    /**
     * Parameters that convert a value with a comma to a list, like {@link SimpleHttpParameters}, but whose
     * {@link #add(CharSequence, List)} adds to the values of a name, like the parameters of the base class.
     */
    private static final class QueryParameters extends SimpleHttpParameters {

        private final Map<CharSequence, List<String>> valuesMap;

        private QueryParameters(Map<CharSequence, List<String>> valuesMap, ConversionService conversionService) {
            super(valuesMap, conversionService);
            this.valuesMap = valuesMap;
        }

        private static QueryParameters of(Map<String, List<String>> multi, ConversionService conversionService) {
            Map<CharSequence, List<String>> copy = new LinkedHashMap<>();
            multi.forEach((name, values) -> copy.put(name, new ArrayList<>(values)));
            return new QueryParameters(copy, conversionService);
        }

        @Override
        public MutableHttpParameters add(CharSequence name, List<CharSequence> values) {
            List<String> existing = valuesMap.computeIfAbsent(name.toString(), k -> new ArrayList<>());
            for (CharSequence value : values) {
                existing.add(value == null ? null : value.toString());
            }
            return this;
        }
    }

    @Override
    public ServletHttpResponse<APIGatewayV2HTTPResponse, ?> getResponse() {
        return response;
    }

    private Map<String, List<String>> getCookieHeaders() {
        List<String> cookies = requestEvent.getCookies();
        return CollectionUtils.isEmpty(cookies)
            ? Collections.emptyMap()
            : Map.of(HttpHeaders.COOKIE, cookies);
    }
}
