package io.micronaut.docs.function.aws;

import io.micronaut.context.annotation.Replaces;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.services.lambda.LambdaAsyncClient;
import software.amazon.awssdk.services.lambda.model.InvokeRequest;
import software.amazon.awssdk.services.lambda.model.InvokeResponse;

import java.util.concurrent.CompletableFuture;

/**
 * Answers in place of AWS Lambda with the name of the function and what was sent to it.
 */
@Singleton
@Replaces(LambdaAsyncClient.class)
@Requires(property = "spec.name", value = "AnalyticsClientTest")
class MockLambdaAsyncClient implements LambdaAsyncClient {

    @Override
    public CompletableFuture<InvokeResponse> invoke(InvokeRequest request) {
        String answer = "\"" + request.functionName() + " received " + request.payload().asUtf8String().replace("\"", "") + "\"";
        return CompletableFuture.completedFuture(InvokeResponse.builder()
            .statusCode(200)
            .payload(SdkBytes.fromUtf8String(answer))
            .build());
    }

    @Override
    public String serviceName() {
        return SERVICE_NAME;
    }

    @Override
    public void close() {
        // nothing to close
    }
}
