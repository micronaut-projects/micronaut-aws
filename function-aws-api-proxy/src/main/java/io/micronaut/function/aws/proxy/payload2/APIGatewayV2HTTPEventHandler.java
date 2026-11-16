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
import io.micronaut.context.ApplicationContext;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.SupplierUtil;
import io.micronaut.http.body.AsyncRequestBodySource;
import io.micronaut.function.aws.proxy.ApiGatewayServletRequest;
import io.micronaut.function.BinaryTypeConfiguration;
import io.micronaut.http.bind.RequestBinderRegistry;
import io.micronaut.http.body.stream.BodySizeLimits;
import io.micronaut.http.form.MultipartReader;
import io.micronaut.http.multipart.CompletedFileUpload;
import io.micronaut.http.server.HttpServerConfiguration;
import io.micronaut.http.server.binding.AsyncRequestBodyFactory;
import io.micronaut.http.server.binding.RequestArgumentSatisfier;
import io.micronaut.servlet.http.BodyBuilder;
import io.micronaut.servlet.http.ServletExchange;
import io.micronaut.servlet.http.ServletHttpHandler;
import jakarta.inject.Singleton;

import java.util.function.Supplier;

/**
 * Implementation of {@link ServletHttpHandler} for input {@link com.amazonaws.services.lambda.runtime.events.ApplicationLoadBalancerRequestEvent} and response {@link com.amazonaws.services.lambda.runtime.events.ApplicationLoadBalancerResponseEvent}.
 * Uses comma separated header values instead of "multiValueHeaders". And puts cookies in "cookies"
 * instead of as "Set-Cookie" headers.
 * @see <a href="https://docs.aws.amazon.com/apigateway/latest/developerguide/http-api-develop-integrations-lambda.html#http-api-develop-integrations-lambda.proxy-format">
 *     Create AWS Lambda proxy integrations for HTTP APIs in API Gateway
 *     </a>
 *
 * @author Tim Yates
 * @since 4.0.0
 */
@Internal
@Singleton
public class APIGatewayV2HTTPEventHandler extends ServletHttpHandler<APIGatewayV2HTTPEvent, APIGatewayV2HTTPResponse> {

    private final Supplier<AsyncRequestBodySource> asyncRequestBodySource;
    private final Supplier<BodySizeLimits> bodySizeLimits = SupplierUtil.memoized(this::bodySizeLimits);
    private final Supplier<MultipartReader.Limits> multipartLimits = SupplierUtil.memoized(() ->
        ApiGatewayServletRequest.multipartLimits(getApplicationContext().findBean(HttpServerConfiguration.class).orElse(null)));

    public APIGatewayV2HTTPEventHandler(ApplicationContext applicationContext) {
        super(applicationContext, applicationContext.getBean(ConversionService.class));
        this.asyncRequestBodySource = SupplierUtil.memoized(() -> applicationContext.findBean(AsyncRequestBodyFactory.class).orElse(null));

        RequestBinderRegistry registry = applicationContext.getBean(RequestArgumentSatisfier.class).getBinderRegistry();
        var original = registry.findArgumentBinder(Argument.of(CompletedFileUpload.class)).orElse(null);
        if (original != null && !(original instanceof LambdaCompletedFileUploadBinder)) {
            long maxFileSize = applicationContext.getProperty("micronaut.server.multipart.max-file-size", Long.class)
                .orElse(HttpServerConfiguration.MultipartConfiguration.DEFAULT_MAX_FILE_SIZE)
                .longValue();
            try {
                registry.addArgumentBinder(new LambdaCompletedFileUploadBinder(maxFileSize, original));
            } catch (UnsupportedOperationException ignored) {
                // Immutable registries receive the Lambda binder through dependency injection.
            }
        }
    }

    @Override
    protected ServletExchange<APIGatewayV2HTTPEvent, APIGatewayV2HTTPResponse> createExchange(
        APIGatewayV2HTTPEvent request,
        APIGatewayV2HTTPResponse response
    ) {
        // If you see cookies: [...] but no headers.cookie, the V2 Payload was not translated to a standard request
        //log.info("=== RAW EVENT JSON: " + JsonMapper.createDefault().writeValueAsString(request));

        APIGatewayV2HTTPEventServletRequest<Object> exchange = new APIGatewayV2HTTPEventServletRequest<>(
            request,
            new APIGatewayV2HTTPResponseServletResponse<>(
                getApplicationContext().getConversionService(),
                getApplicationContext().getBean(BinaryTypeConfiguration.class)
            ),
            applicationContext.getConversionService(),
            applicationContext.getBean(BodyBuilder.class)
        );
        exchange.setAsyncRequestBodySource(asyncRequestBodySource.get());
        exchange.setBodySizeLimits(bodySizeLimits.get());
        exchange.setMultipartLimits(multipartLimits.get());
        return exchange;
    }
}
