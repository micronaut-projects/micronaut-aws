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
package io.micronaut.http.server.tck.lambda;

import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.NonNull;
import io.micronaut.function.aws.proxy.test.BodyUtils;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.cookie.Cookies;
import io.micronaut.http.netty.cookies.NettyCookie;
import io.micronaut.json.JsonMapper;
import io.netty.handler.codec.http.cookie.ClientCookieEncoder;

import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Factory for creating {@link APIGatewayProxyRequestEvent} v1 instances from {@link HttpRequest} instances.
 */
@Internal
public final class APIGatewayProxyRequestEventFactory {

    private static final String COMMA = ",";

    private APIGatewayProxyRequestEventFactory() {
    }

    @NonNull
    public static APIGatewayProxyRequestEvent create(@NonNull HttpRequest<?> request, JsonMapper jsonMapper) {
        Map<String, String> headers = new LinkedHashMap<>();
        Map<String, List<String>> multiHeaders = new LinkedHashMap<>();

        for (String headerName : request.getHeaders().names()) {
            multiHeaders.put(headerName, request.getHeaders().getAll(headerName));
            headers.put(headerName, String.join(COMMA, request.getHeaders().getAll(headerName)));
        }
        try {
            Cookies cookies = request.getCookies();
            boolean many = cookies.getAll().size() > 1;
            cookies.forEach((s, cookie) -> {
                if (cookie instanceof NettyCookie nettyCookie) {
                    if (many) {
                        multiHeaders.computeIfAbsent(HttpHeaders.COOKIE, s1 -> new ArrayList<>())
                            .add(ClientCookieEncoder.STRICT.encode(nettyCookie.getNettyCookie()));
                    } else {
                        headers.put(HttpHeaders.COOKIE, ClientCookieEncoder.STRICT.encode(nettyCookie.getNettyCookie()));
                    }
                }
            });
        } catch (UnsupportedOperationException e) {
            //not all request types support retrieving cookies
        }
        return new APIGatewayProxyRequestEvent() {

            @Override
            public Map<String, String> getHeaders() {
                return headers;
            }

            @Override
            public Map<String, List<String>> getMultiValueHeaders() {
                return multiHeaders;
            }

            @Override
            public Map<String, String> getQueryStringParameters() {
                Map<String, String> result = new HashMap<>();
                for (String paramName : request.getParameters().names()) {
                    result.put(paramName, request.getParameters().get(paramName));
                }
                return result;
            }

            @Override
            public Map<String, List<String>> getMultiValueQueryStringParameters() {
                Map<String, List<String>> result = new HashMap<>();
                for (String paramName : request.getParameters().names()) {
                    result.put(paramName, request.getParameters().getAll(paramName));
                }
                return result;
            }

            @Override
            public String getPath() {
                return request.getPath();
            }

            @Override
            public ProxyRequestContext getRequestContext() {
                // the test client, on the same host
                return new ProxyRequestContext()
                    .withIdentity(new RequestIdentity().withSourceIp("127.0.0.1"));
            }

            @Override
            public String getHttpMethod() {
                return request.getMethodName();
            }

            @Override
            public Boolean getIsBase64Encoded() {
                // bytes are sent as they are, whatever the charset of the request
                return request.getBody().orElse(null) instanceof byte[];
            }

            @Override
            public String getBody() {
                if (request.getBody().orElse(null) instanceof byte[] bytes) {
                    return Base64.getEncoder().encodeToString(bytes);
                }
                return request.getBody()
                    .flatMap(b -> BodyUtils.bodyAsString(jsonMapper,
                        () -> request.getContentType().orElse(null),
                        request::getCharacterEncoding,
                        () -> b)
                    ).orElse(null);
            }
        };
    }
}
