package io.micronaut.http.server.tck.lambda;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.events.ApplicationLoadBalancerRequestEvent;
import com.amazonaws.services.lambda.runtime.events.ApplicationLoadBalancerResponseEvent;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.env.Environment;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.StringUtils;
import io.micronaut.function.aws.MicronautLambdaContext;
import io.micronaut.function.aws.proxy.alb.ApplicationLoadBalancerFunction;
import io.micronaut.function.aws.proxy.alb.ApplicationLoadBalancerResponseEventAdapter;
import io.micronaut.function.aws.proxy.payload1.ApiGatewayProxyRequestEventFunction;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.MediaType;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpResponseWrapper;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.http.tck.ServerUnderTest;
import io.micronaut.json.JsonMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.Map;
import java.util.Optional;

public class GatewayLambdaServerUnderTest implements ServerUnderTest {

    private static final Logger LOG = LoggerFactory.getLogger(GatewayLambdaServerUnderTest.class);

    private ApplicationLoadBalancerFunction function;
    private ApplicationContext applicationContext;
    private Context lambdaContext;

    public GatewayLambdaServerUnderTest(Map<String, Object> properties) {
        properties.putIfAbsent("micronaut.server.context-path", "/");
        properties.put("endpoints.health.service-ready-indicator-enabled", StringUtils.FALSE);
        properties.put("micronaut.function.aws.proxy.test.enabled", StringUtils.FALSE);
        this.applicationContext = ApplicationContext
            .builder(Environment.FUNCTION, MicronautLambdaContext.ENVIRONMENT_LAMBDA, Environment.TEST)
            .eagerInitConfiguration(true)
            .eagerInitSingletons(true)
            .properties(properties)
            .deduceEnvironment(false)
            .start();
        this.function = new ApplicationLoadBalancerFunction(applicationContext);
    }

    @Override
    public <I, O> HttpResponse<O> exchange(HttpRequest<I> request, Argument<O> bodyType) {
        if (request.getBody().isPresent() && request.getContentType().isEmpty() && request instanceof MutableHttpRequest<?> mutable) {
            // a body without a content type is sent as JSON, like the HTTP client sends it
            mutable.contentType(MediaType.APPLICATION_JSON_TYPE);
        }
        ApplicationLoadBalancerRequestEvent requestEvent = ApplicationLoadBalancerRequestEventFactory.create(request, function.getApplicationContext().getBean(JsonMapper.class));
        ApplicationLoadBalancerResponseEvent responseEvent = function.handleRequest(requestEvent, lambdaContext);
        HttpResponse<O> response = new ApplicationLoadBalancerResponseEventAdapter<>(responseEvent, function.getApplicationContext().getBean(ConversionService.class));

        if (bodyType != null && bodyType.getType() == String.class && response.getBody().orElse(null) instanceof byte[]) {
            // the text of a base64 encoded body, as the HTTP client reads it
            HttpResponse<O> adapter = response;
            response = new HttpResponseWrapper<>(adapter) {
                @Override
                public Optional<O> getBody() {
                    return adapter.getBody(bodyType);
                }
            };
        }
        if (LOG.isDebugEnabled()) {
            LOG.debug("Response status: {}", response.getStatus());
        }
        if (response.getStatus().getCode() >= 400) {
            if (LOG.isDebugEnabled()) {
                LOG.debug("Response body: {}", response.getBody(String.class));
            }
            throw new HttpClientResponseException("error " + response.getStatus().getReason() + " (" + response.getStatus().getCode() + ")", response);
        }
        return response;
    }

    @Override
    public <I, O, E> HttpResponse<O> exchange(HttpRequest<I> request, Argument<O> bodyType, Argument<E> errorType) {
        return exchange(request, bodyType);
    }

    @Override
    public ApplicationContext getApplicationContext() {
        return function.getApplicationContext();
    }

    @Override
    public Optional<Integer> getPort() {
        return Optional.of(1234);
    }

    @Override
    public void close() throws IOException {
        applicationContext.close();
        function.close();
    }
}
