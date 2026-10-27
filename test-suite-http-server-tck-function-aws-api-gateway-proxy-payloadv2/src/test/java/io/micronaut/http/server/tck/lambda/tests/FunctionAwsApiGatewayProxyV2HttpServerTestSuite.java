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

import io.micronaut.http.server.tck.WebSocketTckTags;
import org.junit.platform.suite.api.ExcludeClassNamePatterns;
import org.junit.platform.suite.api.ExcludeTags;
import org.junit.platform.suite.api.SelectPackages;
import org.junit.platform.suite.api.Suite;
import org.junit.platform.suite.api.SuiteDisplayName;

@Suite
@SelectPackages({
    "io.micronaut.http.server.tck.tests",
    "io.micronaut.http.server.tck.lambda.tests"
})
// single tests of a class are excluded by ExcludedTestsFilter
// a function reads one request event and returns one response event: it cannot upgrade the connection (websocket,
// protocol-upgrade), has no HTTP trailers, no upstream cancellation or back-pressure of a raw proxy (upstream-cancellation,
// streaming-relay), no event loop for non-blocking routes (non-blocking-threads), no streamed multipart parts
// (streaming-multipart) and no request size limit of its own, API Gateway and Lambda limit the payload (max-request-size);
// fuzz: the fuzz suite drives an EmbeddedServer over raw sockets
// multipart: the in-memory server under test cannot encode the MultipartBody of the client into an event
@ExcludeTags({WebSocketTckTags.WEBSOCKET, "protocol-upgrade", "trailers", "upstream-cancellation", "streaming-relay", "non-blocking-threads", "streaming-multipart", "max-request-size", "fuzz", "multipart"})
@ExcludeClassNamePatterns({
    "io.micronaut.http.server.tck.tests.raw.RawProxyTest",                                 // relays a raw connection, a function has none
    "io.micronaut.http.server.tck.tests.raw.UpgradeRelayTest",                             // upgrades the connection, a function has none
    "io.micronaut.http.server.tck.tests.raw.TrailersRelayTest",                            // relays HTTP trailers, which an event cannot carry
    "io.micronaut.http.server.tck.tests.websocket.FunctionalWebSocketRouteTest",           // WebSocket, a function cannot upgrade the connection
    "io.micronaut.http.server.tck.tests.websocket.ServerWebSocketTest",                    // WebSocket, a function cannot upgrade the connection
    "io.micronaut.http.server.tck.tests.UnconsumedStreamingBodyTest",                      // the event carries the whole body before the route runs, there is no unconsumed stream
    "io.micronaut.http.server.tck.tests.routing.HandlerRoutePortTest",                     // routes by the local port, a function listens on no port
    "io.micronaut.http.server.tck.tests.routing.HandlerRoutePortPropertyTest",             // routes by the local port, a function listens on no port
    "io.micronaut.http.server.tck.tests.fuzz.HttpServerFuzzTest",                          // drives an EmbeddedServer over raw sockets
    "io.micronaut.http.server.tck.tests.MaxRequestSizeTest",                               // API Gateway and Lambda limit the payload, the function has no request size limit of its own
    "io.micronaut.http.server.tck.tests.exceptions.BodyWriterExceptionTest",               // TODO: an error of the body writer is answered by the error routes only in micronaut-servlet-core 6.3, which is not released yet
    "io.micronaut.http.server.tck.tests.staticresources.PreCompressedStaticResourcesTest", // opens a URL to the server, the in-memory server under test has no socket
    "io.micronaut.http.server.tck.tests.routing.PropagatedContextParityTest",              // opens a connection to the server, the in-memory server under test has no socket
    "io.micronaut.http.server.tck.tests.forms.FormBindingDeadlockTest",                    // asserts the server detects a form binding deadlock; the event carries the whole form before the route runs, there is none to detect
    "io.micronaut.http.server.tck.tests.FilterProxyTest",                                  // proxies the request with the ProxyHttpClient to the EmbeddedServer, which a function does not have
    "io.micronaut.http.server.tck.tests.hateoas.JsonErrorTest",                            // binds the error response with the JSON codec of the HTTP client, the in-memory server under test has none
    "io.micronaut.http.server.tck.tests.hateoas.VndErrorTest",                             // binds the error response with the JSON codec of the HTTP client, the in-memory server under test has none
    "io.micronaut.http.server.tck.tests.forms.FormsSubmissionsWithListsTest",              // replaced by FormsSubmissionsWithListsFirstValueTest, which keeps only the first value of a repeated form key
    "io.micronaut.http.server.tck.tests.forms.UploadTest",                                 // the in-memory server under test cannot encode the MultipartBody of the client into an event
})
@SuiteDisplayName("HTTP Server TCK for Function AWS API Gateway Proxy v2 Event model")
public class FunctionAwsApiGatewayProxyV2HttpServerTestSuite {
}
