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
 * Excludes the single tests of a TCK class the API Gateway proxy test server function cannot pass, where the suite annotations of
 * {@link MicronautLambdaHandlerHttpServerTestSuite} can only exclude whole classes or tags.
 */
public final class ExcludedTestsFilter implements PostDiscoveryFilter {

    private static final String TESTS = "io.micronaut.http.server.tck.tests.";

    private static final String SERVLET_CORE_6_3 =
        "TODO: an error of the first element of a streamed body is answered by the error routes only in micronaut-servlet-core 6.3, which is not released yet";

    private static final String BUFFERED_RESPONSE =
        "the function writes the whole response into the event it returns, nothing reaches the client before the route ends";

    private static final String BODY_IN_MEMORY =
        "the event carries the whole body in memory before the route runs, there is no buffer limit to apply";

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
            BODY_IN_MEMORY)
    );

    @Override
    public FilterResult apply(TestDescriptor descriptor) {
        if (descriptor.getSource().orElse(null) instanceof MethodSource method) {
            String reason = EXCLUDED.get(method.getClassName() + "#" + method.getMethodName());
            if (reason != null) {
                return FilterResult.excluded(reason);
            }
        }
        return FilterResult.included("not excluded for the API Gateway proxy test server function");
    }
}
