package io.micronaut.function.aws.proxy;

import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPEvent;
import com.amazonaws.services.lambda.runtime.events.ApplicationLoadBalancerRequestEvent;
import io.micronaut.core.convert.ArgumentConversionContext;
import io.micronaut.core.convert.ConversionContext;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.convert.MutableConversionService;
import io.micronaut.core.convert.exceptions.ConversionErrorException;
import io.micronaut.core.type.Argument;
import io.micronaut.function.aws.proxy.alb.ApplicationLoadBalancerServletRequest;
import io.micronaut.function.aws.proxy.payload1.ApiGatewayProxyServletRequest;
import io.micronaut.function.aws.proxy.payload2.APIGatewayV2HTTPEventServletRequest;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.ServerHttpRequest;
import io.micronaut.http.body.ByteBody;
import io.micronaut.http.body.CloseableByteBody;
import io.micronaut.http.form.FormCapableHttpRequest;
import io.micronaut.http.multipart.RawFormField;
import io.micronaut.http.server.HttpServerConfiguration;
import io.micronaut.http.body.DirectByteBodyAccess;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An API Gateway request, and the mutable view of one.
 */
class ApiGatewayServletRequestTest {

    @Test
    void aMethodMicronautDoesNotKnowIsCalledAsTheEventSpellsIt() {
        APIGatewayV2HTTPEventServletRequest<Object> v2 = request("PURGE", "/purge", null, null, null);
        assertEquals(HttpMethod.CUSTOM, v2.getMethod());
        assertEquals("PURGE", v2.getMethodName());
        assertEquals("GET", request("GET", "/", null, null, null).getMethodName());

        APIGatewayProxyRequestEvent v1Event = new APIGatewayProxyRequestEvent()
            .withHttpMethod("PURGE")
            .withPath("/purge");
        ApiGatewayProxyServletRequest<Object> v1 = new ApiGatewayProxyServletRequest<>(v1Event, null, ConversionService.SHARED, null);
        assertEquals("PURGE", v1.getMethodName());

        ApplicationLoadBalancerRequestEvent albEvent = new ApplicationLoadBalancerRequestEvent();
        albEvent.setHttpMethod("PURGE");
        albEvent.setPath("/purge");
        ApplicationLoadBalancerServletRequest<Object> alb = new ApplicationLoadBalancerServletRequest<>(albEvent, null, ConversionService.SHARED, null);
        assertEquals("PURGE", alb.getMethodName());
    }

    @Test
    void theRemoteAddressIsTheSourceIpOfTheEvent() {
        InetSocketAddress v2 = request("GET", "/", null, null, "203.0.113.5").getRemoteAddress();
        assertEquals("203.0.113.5", v2.getAddress().getHostAddress());

        APIGatewayProxyRequestEvent.RequestIdentity identity = new APIGatewayProxyRequestEvent.RequestIdentity();
        identity.setSourceIp("198.51.100.7");
        APIGatewayProxyRequestEvent.ProxyRequestContext context = new APIGatewayProxyRequestEvent.ProxyRequestContext();
        context.setIdentity(identity);
        APIGatewayProxyRequestEvent v1Event = new APIGatewayProxyRequestEvent()
            .withHttpMethod("GET")
            .withPath("/")
            .withRequestContext(context);
        ApiGatewayProxyServletRequest<Object> v1 = new ApiGatewayProxyServletRequest<>(v1Event, null, ConversionService.SHARED, null);
        assertEquals("198.51.100.7", v1.getRemoteAddress().getAddress().getHostAddress());

        // a source IP that is not an IP address is not the address of the client
        InetSocketAddress invalid = request("GET", "/", null, null, "not-an-ip").getRemoteAddress();
        assertNotEquals("not-an-ip", invalid);
        InetSocketAddress none = request("GET", "/", null, null, null).getRemoteAddress();
        assertEquals(none, invalid);
    }

    @Test
    void aRequestOrAViewUnwrapsToTheApiGatewayRequest() {
        APIGatewayV2HTTPEventServletRequest<Object> request = request("GET", "/", null, null, null);
        MutableHttpRequest<Object> view = request.mutate();

        assertSame(request, ApiGatewayServletRequest.unwrap(request));
        assertSame(request, ApiGatewayServletRequest.unwrap(view));
        assertSame(request, ApiGatewayServletRequest.unwrap(view.mutate()));
        assertNull(ApiGatewayServletRequest.unwrap(HttpRequest.GET("/")));
    }

    @Test
    void theMultipartLimitsHaveTheDefaultsOfTheServer() {
        HttpServerConfiguration configuration = new HttpServerConfiguration();
        assertEquals(ApiGatewayServletRequest.multipartLimits(configuration), ApiGatewayServletRequest.multipartLimits(null));
    }

    @Test
    void closingTheRequestRunsEveryDisposalResource() {
        APIGatewayV2HTTPEventServletRequest<Object> request = request("GET", "/", null, null, null);
        List<String> disposed = new ArrayList<>();
        request.addDisposalResource(() -> disposed.add("first"));
        request.addDisposalResource(() -> {
            throw new IllegalStateException("cannot dispose");
        });
        ((FormCapableHttpRequest<?>) request.mutate()).addDisposalResource(() -> disposed.add("third"));

        request.close();

        assertEquals(List.of("first", "third"), disposed);
        assertThrows(NullPointerException.class, () -> request.addDisposalResource(null));
    }

    @Test
    void theAsyncRequestBodyComesFromTheSource() {
        APIGatewayV2HTTPEventServletRequest<Object> request = request("GET", "/", null, null, null);
        assertNull(request.asyncRequestBody(request));

        List<HttpRequest<?>> asked = new ArrayList<>();
        request.setAsyncRequestBodySource(r -> {
            asked.add(r);
            return null;
        });
        MutableHttpRequest<Object> view = request.mutate();
        assertNull(request.asyncRequestBody(request));
        assertNull(((io.micronaut.http.body.AsyncRequestBodySource) view).asyncRequestBody(view));

        // the request and its view each ask the source, for the request they are given
        assertEquals(2, asked.size());
        assertSame(request, asked.get(0));
        assertSame(view, asked.get(1));
    }

    @Test
    void aRequestThatIsNoFormHasNoFormFields() {
        APIGatewayV2HTTPEventServletRequest<Object> request = request("POST", "/", MediaType.APPLICATION_JSON, "{}", null);
        assertFalse(request.hasFormBody());
        assertThrows(IllegalStateException.class, request::getRawFormFields);

        CloseableByteBody bytes = request.byteBodyFactory().copyOf("a=1", StandardCharsets.UTF_8);
        assertThrows(IllegalStateException.class, () -> request.getEncodedFormFields(bytes));

        APIGatewayV2HTTPEventServletRequest<Object> noContentType = request("POST", "/", null, "a=1", null);
        assertThrows(IllegalStateException.class, () -> noContentType.getRawFormFields(noContentType.byteBody()));
    }

    @Test
    void aFormWhoseBodyAFilterSetIsNoForm() {
        APIGatewayV2HTTPEventServletRequest<Object> request = request("POST", "/", MediaType.APPLICATION_FORM_URLENCODED, "a=1", null);
        assertTrue(request.hasFormBody());
        assertNotNull(request.byteBodyDirect());

        request.body("set");

        assertFalse(request.hasFormBody());
        assertNull(request.byteBodyDirect());
        assertEquals("set", request.getBody().orElseThrow());
        assertThrows(IllegalStateException.class, request::getRawFormFields);
    }

    @Test
    void theParametersOfAFormWhoseBodyAFilterSetOrClearedAreThoseOfItsQueryOnly() {
        APIGatewayV2HTTPEventServletRequest<Object> request = request("POST", "/", MediaType.APPLICATION_FORM_URLENCODED, "a=1", null,
            Map.of("q", "2"));
        assertEquals("1", request.getParameters().get("a"));

        MutableHttpRequest<Object> view = request.mutate();
        view.body(null);
        assertFalse(((FormCapableHttpRequest<?>) view).hasFormBody());
        assertNull(view.getParameters().get("a"));
        assertEquals("2", view.getParameters().get("q"));
        // the request keeps its form
        assertEquals("1", request.getParameters().get("a"));

        request.body("set");
        assertNull(request.getParameters().get("a"));
        assertEquals("2", request.getParameters().get("q"));
    }

    @Test
    void theParametersOfANewUriAreTheParametersOfTheRequest() {
        APIGatewayV2HTTPEventServletRequest<Object> request = request("GET", "/items", Map.of("a", "1"));
        assertEquals("1", request.getParameters().get("a"));

        // the same query: the parameters are kept
        request.uri(URI.create("/other?a=1"));
        assertEquals("1", request.getParameters().get("a"));

        request.uri(URI.create("/items?b=2&b=3"));

        assertNull(request.getParameters().get("a"));
        assertEquals(List.of("2", "3"), request.getParameters().getAll("b"));
        assertEquals("/items", request.getPath());
    }

    @Test
    void aViewSharesTheHeadersAndAttributesOfTheRequestAndHasItsOwnUriAndBody() {
        APIGatewayV2HTTPEventServletRequest<Object> request = request("POST", "/items", MediaType.TEXT_PLAIN, "text", "203.0.113.5");
        // the body the body binder decoded for the route
        request.setParsedBody("text");
        MutableHttpRequest<Object> view = request.mutate();

        assertNotSame(request, view);
        assertSame(view, view.cookie(io.micronaut.http.cookie.Cookie.of("a", "b")));
        view.getHeaders().add("X-View", "1");
        assertEquals("1", request.getHeaders().get("X-View"));
        view.getAttributes().put("attribute", "value");
        assertEquals("value", request.getAttributes().get("attribute", String.class).orElseThrow());
        assertSame(request.getCookies(), view.getCookies());
        assertEquals(request.getMethod(), view.getMethod());
        assertEquals(request.getMethodName(), view.getMethodName());
        assertEquals(request.getUri(), view.getUri());
        assertEquals(request.getRemoteAddress(), view.getRemoteAddress());
        assertEquals(request.getServerAddress(), view.getServerAddress());
        assertEquals(request.getServerName(), view.getServerName());
        assertEquals(request.isSecure(), view.isSecure());
        assertEquals(request.getHttpVersion(), view.getHttpVersion());
        assertEquals("text", view.getBody(Argument.STRING).orElseThrow());

        ServerHttpRequest<?> serverView = (ServerHttpRequest<?>) view;
        assertSame(request.byteBody(), serverView.byteBody());
        assertNotNull(serverView.byteBodyFactory());
        assertSame(request.byteBodyDirect(), ((DirectByteBodyAccess) view).byteBodyDirect());

        view.uri(URI.create("/other?c=4"));
        view.body("changed");

        assertEquals(URI.create("/other?c=4"), view.getUri());
        assertEquals("4", view.getParameters().get("c"));
        assertEquals("/items", request.getPath());
        assertEquals("changed", view.getBody().orElseThrow());
        assertEquals("changed", view.getBody(Argument.STRING).orElseThrow());
        assertEquals("text", request.getBody(Argument.STRING).orElseThrow());
        assertNull(((DirectByteBodyAccess) view).byteBodyDirect());

        // a view of the view keeps its changes
        MutableHttpRequest<Object> viewOfView = view.mutate();
        assertEquals(URI.create("/other?c=4"), viewOfView.getUri());
        assertEquals("changed", viewOfView.getBody().orElseThrow());

        view.body(null);
        assertTrue(view.getBody().isEmpty());
    }

    @Test
    void theParametersOfAViewAreACopyOfThoseOfTheRequest() {
        APIGatewayV2HTTPEventServletRequest<Object> request = request("GET", "/items", Map.of("a", "1"));
        MutableHttpRequest<Object> view = request.mutate();
        view.setConversionService(ConversionService.SHARED);

        view.getParameters().add("added", "2");
        view.setConversionService(ConversionService.SHARED);

        assertEquals("1", view.getParameters().get("a"));
        assertEquals(Integer.valueOf(2), view.getParameters().get("added", Integer.class).orElseThrow());
        assertTrue(view.getParameters().names().contains("added"));
        assertEquals(2, view.getParameters().values().size());
        assertNull(request.getParameters().get("added"));

        // a view of the view has the parameters added to the view, and its own changes
        MutableHttpRequest<Object> viewOfView = view.mutate();
        assertEquals("2", viewOfView.getParameters().get("added"));
        viewOfView.getParameters().add("more", "3");
        assertNull(view.getParameters().get("more"));

        // the parameters of a new query are those of the new URI only
        viewOfView.uri(URI.create("/items?b=5"));
        assertNull(viewOfView.getParameters().get("added"));
        assertEquals("5", viewOfView.getParameters().get("b"));
    }

    @Test
    void aViewWhoseUriChangesOnlyItsPathHasTheParametersAddedToTheRequest() {
        APIGatewayV2HTTPEventServletRequest<Object> request = request("GET", "/items", Map.of("a", "1"));
        request.getParameters().add("added", "2");
        MutableHttpRequest<Object> view = request.mutate();

        view.uri(URI.create("/elsewhere?" + request.getUri().getRawQuery()));

        assertEquals("1", view.getParameters().get("a"));
        assertEquals("2", view.getParameters().get("added"));
        // and a change of them stays in the view
        view.getParameters().add("more", "3");
        assertNull(request.getParameters().get("more"));

        // the parameters of a view are those of its own URI once it has one, whatever the request becomes before
        // they are first read
        APIGatewayV2HTTPEventServletRequest<Object> unread = request("GET", "/items", Map.of("q", "1"));
        unread.getParameters().add("added", "2");
        MutableHttpRequest<Object> unreadView = unread.mutate();
        unreadView.uri(URI.create("/other?q=1"));
        unread.uri(URI.create("/items?q=2"));
        unread.getParameters().add("later", "3");
        assertEquals("q=1", unreadView.getUri().getRawQuery());
        assertEquals("1", unreadView.getParameters().get("q"));
        assertEquals("2", unreadView.getParameters().get("added"));
        assertNull(unreadView.getParameters().get("later"));

        // a view whose URI was never set keeps the URI of the parameters it read, whatever the request becomes
        APIGatewayV2HTTPEventServletRequest<Object> original = request("GET", "/items", Map.of("q", "1"));
        MutableHttpRequest<Object> reading = original.mutate();
        assertEquals("1", reading.getParameters().get("q"));
        original.uri(URI.create("/items?q=2"));
        assertEquals("q=1", reading.getUri().getRawQuery());
        assertEquals("1", reading.getParameters().get("q"));
        assertEquals("2", original.getParameters().get("q"));

        // and whatever it becomes after they were
        MutableHttpRequest<Object> moved = request.mutate();
        moved.getParameters().add("mine", "4");
        moved.uri(URI.create("/other?" + request.getUri().getRawQuery()));
        request.uri(URI.create("/items?a=9"));
        request.getParameters().add("added", "7");
        assertEquals("a=1", moved.getUri().getRawQuery());
        assertEquals("1", moved.getParameters().get("a"));
        assertEquals(List.of("2"), moved.getParameters().getAll("added"));
        assertEquals("4", moved.getParameters().get("mine"));

        // and the conversion service set on its parameters stays theirs
        MutableHttpRequest<Object> converting = request.mutate();
        MutableConversionService custom = MutableConversionService.create();
        custom.addConverter(String.class, Wrapped.class, Wrapped::new);
        converting.getParameters().setConversionService(custom);
        converting.uri(URI.create("/other?" + request.getUri().getRawQuery()));
        assertEquals(new Wrapped("9"), converting.getParameters().get("a", Wrapped.class).orElseThrow());
        // whose query changes too, without the parameters added to it before
        converting.getParameters().add("dropped", "1");
        converting.uri(URI.create("/again?a=10"));
        assertEquals(new Wrapped("10"), converting.getParameters().get("a", Wrapped.class).orElseThrow());
        assertNull(converting.getParameters().get("dropped"));

        // as does a conversion service set on the view before its parameters are first read
        MutableHttpRequest<Object> early = request.mutate();
        early.setConversionService(custom);
        assertEquals(new Wrapped("9"), early.getParameters().get("a", Wrapped.class).orElseThrow());

        // the values of the event its URI does not tell apart stay those of the request
        APIGatewayV2HTTPEventServletRequest<Object> combined = request("GET", "/items", Map.of("q", "a,b"));
        MutableHttpRequest<Object> path = combined.mutate();
        path.uri(URI.create("/other?" + combined.getUri().getRawQuery()));
        assertEquals(List.of("a", "b"), path.getParameters().getAll("q"));

        // a view given another query keeps the parameters of its URI only, even once the request has that query
        MutableHttpRequest<Object> other = request.mutate();
        other.uri(URI.create("/elsewhere?b=5"));
        request.uri(URI.create("/items?b=5"));
        request.getParameters().add("later", "6");
        assertEquals("5", other.getParameters().get("b"));
        assertNull(other.getParameters().get("added"));
        assertNull(other.getParameters().get("later"));
    }

    @Test
    void theConversionServiceSetOnAViewConvertsItsBodyToo() {
        APIGatewayV2HTTPEventServletRequest<Object> request = request("GET", "/items", Map.of("a", "9"));
        MutableConversionService custom = MutableConversionService.create();
        custom.addConverter(String.class, Wrapped.class, Wrapped::new);
        Argument<Wrapped> type = Argument.of(Wrapped.class);

        MutableHttpRequest<Object> view = request.mutate();
        view.setConversionService(custom);
        view.body("text");
        assertEquals(new Wrapped("text"), view.getBody(type).orElseThrow());
        assertEquals(new Wrapped("text"), view.getBody(ConversionContext.of(type)).orElseThrow());

        // and a view made of it converts its body and parameters as it does
        MutableHttpRequest<?> nested = view.mutate();
        assertEquals(new Wrapped("text"), nested.getBody(type).orElseThrow());
        assertEquals(new Wrapped("9"), nested.getParameters().get("a", Wrapped.class).orElseThrow());

        // while the request, and another view of it, keep the conversion service of the request
        MutableHttpRequest<Object> other = request.mutate();
        other.body("text");
        assertThrows(ConversionErrorException.class, () -> other.getBody(type));
        assertTrue(other.getBody(ConversionContext.of(type)).isEmpty());
    }

    @Test
    void aConversionContextConvertsTheBodyOfARequestWithItsOwnConversionService() {
        APIGatewayV2HTTPEventServletRequest<Object> request = request("POST", "/items", MediaType.TEXT_PLAIN, "text", null);
        request.setParsedBody("text");
        ArgumentConversionContext<Wrapped> context = ConversionContext.of(Wrapped.class);
        assertTrue(request.getBody(context).isEmpty());
        MutableConversionService custom = MutableConversionService.create();
        custom.addConverter(String.class, Wrapped.class, Wrapped::new);
        request.setConversionService(custom);
        assertEquals(new Wrapped("text"), request.getBody(context).orElseThrow());
        // and that of a view without one of its own
        assertEquals(new Wrapped("text"), request.mutate().getBody(context).orElseThrow());
    }

    @Test
    void theFormFieldsOfAViewAreThoseOfTheRequestUntilItsBodyIsSet() {
        APIGatewayV2HTTPEventServletRequest<Object> request = request("POST", "/form", MediaType.APPLICATION_FORM_URLENCODED, "a=1&b=%32", null);
        MutableHttpRequest<Object> view = request.mutate();
        FormCapableHttpRequest<?> form = (FormCapableHttpRequest<?>) view;

        assertTrue(form.hasFormBody());
        assertEquals(List.of("a=1", "b=2"), fields(form.getRawFormFields()));
        assertEquals(List.of("a=1", "b=%32"), fields(form.getEncodedFormFields(request.byteBody().split(ByteBody.SplitBackpressureMode.FASTEST))));
        assertEquals(List.of("a=1", "b=2"), fields(form.getRawFormFields(request.byteBody().split(ByteBody.SplitBackpressureMode.FASTEST))));

        view.body(Map.of());

        assertFalse(form.hasFormBody());
        assertThrows(IllegalStateException.class, form::getRawFormFields);
        CloseableByteBody bytes = request.byteBodyFactory().copyOf("a=1", StandardCharsets.UTF_8);
        assertThrows(IllegalStateException.class, () -> form.getRawFormFields(bytes));
        assertThrows(IllegalStateException.class, () -> form.getEncodedFormFields(request.byteBody()));
        // the request itself still has its form
        assertTrue(request.hasFormBody());
    }

    private static List<String> fields(org.reactivestreams.Publisher<RawFormField> fields) {
        return Flux.from(fields).map(field -> {
            try (field) {
                String value = ((io.micronaut.http.body.AvailableByteBody) field.byteBody()).toString(StandardCharsets.UTF_8);
                return field.metadata().name() + "=" + value;
            }
        }).collectList().block();
    }

    private static void assertNotEquals(String text, InetSocketAddress address) {
        assertTrue(address == null || address.getAddress() == null || !text.equals(address.getAddress().getHostAddress()));
    }

    /**
     * A type only a conversion service set on the parameters converts a parameter to.
     */
    private record Wrapped(String value) {
    }

    private static APIGatewayV2HTTPEventServletRequest<Object> request(String method, String path, Map<String, String> query) {
        return request(method, path, null, null, null, query);
    }

    private static APIGatewayV2HTTPEventServletRequest<Object> request(String method, String path, String contentType, String body, String sourceIp) {
        return request(method, path, contentType, body, sourceIp, null);
    }

    private static APIGatewayV2HTTPEventServletRequest<Object> request(String method, String path, String contentType, String body, String sourceIp,
                                                                       Map<String, String> query) {
        APIGatewayV2HTTPEvent event = new APIGatewayV2HTTPEvent();
        event.setQueryStringParameters(query);
        Map<String, String> headers = new HashMap<>();
        if (contentType != null) {
            headers.put(HttpHeaders.CONTENT_TYPE, contentType);
        }
        event.setHeaders(headers);
        event.setRawPath(path);
        event.setBody(body);
        event.setRequestContext(APIGatewayV2HTTPEvent.RequestContext.builder()
            .withHttp(APIGatewayV2HTTPEvent.RequestContext.Http.builder().withMethod(method).withPath(path).withSourceIp(sourceIp).build())
            .build());
        return new APIGatewayV2HTTPEventServletRequest<>(event, null, ConversionService.SHARED, null);
    }
}
