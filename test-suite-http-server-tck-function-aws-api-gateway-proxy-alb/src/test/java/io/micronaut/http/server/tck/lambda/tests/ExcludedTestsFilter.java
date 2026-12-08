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
package io.micronaut.http.server.tck.lambda.tests;

import org.junit.platform.engine.FilterResult;
import org.junit.platform.engine.TestDescriptor;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.PostDiscoveryFilter;

import java.util.Map;

/**
 * Excludes the single tests of a TCK class the Application Load Balancer function cannot pass, where the suite annotations of
 * {@link ApplicationLoadBalancerTckTestSuite} can only exclude whole classes or tags.
 */
public final class ExcludedTestsFilter implements PostDiscoveryFilter {

    private static final String TESTS = "io.micronaut.http.server.tck.tests.";

    private static final String SERVLET_CORE_6_3 =
        "TODO: an error of the first element of a streamed body is answered by the error routes only in micronaut-servlet-core 6.3, which is not released yet";

    private static final String BUFFERED_RESPONSE =
        "the function writes the whole response into the event it returns, nothing reaches the client before the route ends";

    private static final String BODY_IN_MEMORY =
        "the event carries the whole body in memory before the route runs, there is no buffer limit to apply";

    private static final String NO_SOCKET =
        "the in-memory server under test has no socket, the test opens a connection or a URL to the server";

    private static final Map<String, String> EXCLUDED = Map.ofEntries(
        Map.entry(TESTS + "routing.HandlerRouteBodyElementsTest#failureOfTheFirstElementReachesTheErrorRoutes",
            SERVLET_CORE_6_3),
        Map.entry(TESTS + "routing.HandlerRouteBodyElementsTest#failureOfTheFirstElementIsAnsweredLikeAnErrorOfTheRoute",
            SERVLET_CORE_6_3),
        Map.entry(TESTS + "routing.HandlerRouteBodyElementsTest#slowReaderPausesTheSource",
            BUFFERED_RESPONSE),
        Map.entry(TESTS + "routing.HandlerRouteBodyElementsTest#failureOfALaterElementEndsTheResponseAbruptly",
            BUFFERED_RESPONSE),
        Map.entry(TESTS + "routing.HandlerRouteBodyElementsTest#clientDisconnectClosesTheSource",
            BUFFERED_RESPONSE),
        Map.entry(TESTS + "routing.HandlerRouteBodyElementsTest#streamingByteBodyElementIsWrittenAsItArrives",
            BUFFERED_RESPONSE),
        Map.entry(TESTS + "routing.HandlerRouteServerSentEventsTest#failureAfterTheFirstEventEndsTheStreamAbruptly",
            BUFFERED_RESPONSE),
        Map.entry(TESTS + "routing.HandlerRouteServerSentEventsTest#blockingHandlerFailureAfterTheFirstEventEndsTheStreamAbruptly",
            BUFFERED_RESPONSE),
        Map.entry(TESTS + "routing.HandlerRouteServerSentEventsTest#clientDisconnectClosesTheEmitter",
            BUFFERED_RESPONSE),
        Map.entry(TESTS + "routing.HandlerRouteServerSentEventsTest#slowReaderPausesABlockingSender",
            BUFFERED_RESPONSE),
        Map.entry(TESTS + "routing.AsyncRequestBodyTest#aBodyTooLargeToDecodeIsAnsweredLikeForAController",
            BODY_IN_MEMORY),
        Map.entry(TESTS + "body.AsyncRequestBodyTest#aBodyTooLargeToDecodeIsAnsweredLikeABodyArgument",
            BODY_IN_MEMORY),
        Map.entry(TESTS + "body.AsyncRequestBodyTest#theBufferLimitAppliesOnlyToWhatIsDecodedInMemoryWhenItIsSmallerThanWhatArrivesFirst",
            BODY_IN_MEMORY),
        Map.entry(TESTS + "forms.FormsJacksonAnnotationsTest#httpClientFormSubmissionsDoesNotSupportJacksonAnnotations",
            "the in-memory server under test encodes a bean body as JSON, not as a form like the HTTP client"),
        Map.entry(TESTS + "ErrorHandlerFluxTest#testErrorHandlerWithFluxChunkedSignaledDelayedError",
            "the in-memory server under test has no connection to end abruptly, the error of the response reaches the test"),
        Map.entry(TESTS + "routing.HandlerRouteServerSentEventsTest#eventStreamIsNotCompressed",
            NO_SOCKET),
        Map.entry(TESTS + "routing.HandlerRouteServerSentEventsTest#senderThatDoesNotWaitOverflowsTheQueue",
            NO_SOCKET),
        Map.entry(TESTS + "routing.HandlerRouteConsumesAllTest#aBodyWithoutAContentTypeIsRead",
            "the in-memory server under test sends a body as JSON when the request has no content type, like the HTTP client does"),
        Map.entry(TESTS + "routing.HandlerRouteConditionCombinationsTest#theClientAddressAsTheServerResolvesItSelectsARoute",
            "an Application Load Balancer event carries no client address")
    );

    @Override
    public FilterResult apply(TestDescriptor descriptor) {
        if (descriptor.getSource().orElse(null) instanceof MethodSource method) {
            String reason = EXCLUDED.get(method.getClassName() + "#" + method.getMethodName());
            if (reason != null) {
                return FilterResult.excluded(reason);
            }
        }
        return FilterResult.included("not excluded for the Application Load Balancer function");
    }
}
