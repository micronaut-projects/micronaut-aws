package io.micronaut.function.aws.proxy.test

import com.sun.net.httpserver.HttpServer
import io.micronaut.context.ApplicationContext
import io.micronaut.context.ApplicationContextProvider
import io.micronaut.context.annotation.Property
import io.micronaut.context.env.Environment
import io.micronaut.function.aws.MicronautLambdaContext
import io.micronaut.function.aws.proxy.payload2.APIGatewayV2HTTPEventFunction
import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Head
import io.micronaut.http.annotation.Post
import io.micronaut.http.annotation.QueryValue
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.uri.UriBuilder
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import spock.lang.Issue
import spock.lang.Specification

import jakarta.inject.Inject
import jakarta.inject.Named

import java.nio.charset.StandardCharsets

@MicronautTest
@Property(name = 'micronaut.server.port', value = '18111')
class AwsApiProxyTestServerSpec extends Specification {
    @Inject
    @Client('/')
    HttpClient client

    @Inject
    @Named('HttpServer')
    ApplicationContextProvider applicationContextProvider

    void 'nested Lambda context does not create an embedded server'() {
        expect:
        applicationContextProvider instanceof APIGatewayV2HTTPEventFunction

        when:
        ApplicationContext lambdaContext = applicationContextProvider.applicationContext

        then:
        lambdaContext.environment.activeNames.contains(Environment.FUNCTION)
        lambdaContext.environment.activeNames.contains(MicronautLambdaContext.ENVIRONMENT_LAMBDA)
        !lambdaContext.containsBean(EmbeddedServer)
        !lambdaContext.containsBean(HttpServer)
    }

    void 'test invoke function via server'() {
        when:
        String result = client.toBlocking().retrieve('/test')

        then:
        result == 'good'
    }

    void 'test invoke post via server'() {
        when:
        String result = client.toBlocking().retrieve(HttpRequest.POST('/test', "body")
                                        .contentType(MediaType.TEXT_PLAIN), String)

        then:
        result == 'goodbody'
    }

    void 'query values are picked up'() {
        when:
        String result = client.toBlocking().retrieve(HttpRequest.GET('/test-param?foo=bar')
                                        .contentType(MediaType.TEXT_PLAIN), String)

        then:
        result == 'get:bar'
    }

    void 'query values with special chars are not double decoded'() {
        when:
        URI uri = UriBuilder.of("/test-param").queryParam("foo", "prebar postbar").build()
        HttpRequest<?> request = HttpRequest.GET(uri).contentType(MediaType.TEXT_PLAIN)
        String result = client.toBlocking().retrieve(request, String)

        then:
        result == 'get:prebar postbar'
    }

    void 'test invoke post that returns empty body'() {
        when:
        HttpResponse<?> response = client.toBlocking()
                .exchange(HttpRequest.POST('/empty-body', "Foo").contentType(MediaType.TEXT_PLAIN))

        then:
        response.status == HttpStatus.NO_CONTENT
        !response.body.isPresent()
    }

    @Issue('https://github.com/micronaut-projects/micronaut-aws/issues/1545')
    void 'can return a ByteArray'() {
        when:
        HttpResponse<?> response = client.toBlocking()
                .exchange(HttpRequest.GET('/byte-array'), String)

        then:
        response.status == HttpStatus.OK
        "Hello World" == response.body.get()
    }

    void 'a HEAD request has no body'() {
        when:
        HttpResponse<?> response = client.toBlocking().exchange(HttpRequest.HEAD('/test'))

        then:
        response.status == HttpStatus.OK
        !response.body.isPresent()
    }

    void 'a HEAD response keeps its length without a body'() {
        when:
        HttpResponse<?> response = client.toBlocking().exchange(HttpRequest.HEAD('/known-length'))

        then:
        response.status == HttpStatus.OK
        response.headers.get(HttpHeaders.CONTENT_LENGTH) == '11'
        !response.body.isPresent()
    }

    void 'every value of a header is sent'() {
        when:
        HttpResponse<?> response = client.toBlocking().exchange(HttpRequest.GET('/multi-header'), String)

        then:
        response.status == HttpStatus.OK
        response.headers.getAll('X-Multi') == ['first', 'second']
    }

    @Controller
    static class TestController {
        @Get(value = '/multi-header', produces = MediaType.TEXT_PLAIN)
        HttpResponse<String> multiHeader() {
            HttpResponse<String> response = HttpResponse.ok('multi')
            response.headers.add('X-Multi', 'first')
            response.headers.add('X-Multi', 'second')
            response
        }

        @Head('/known-length')
        HttpResponse<?> knownLength() {
            HttpResponse.ok().header(HttpHeaders.CONTENT_LENGTH, '11')
        }

        @Get(value = '/test', produces = MediaType.TEXT_PLAIN)
        String test() {
            'good'
        }

        @Post(value = '/test', processes = MediaType.TEXT_PLAIN)
        String test(@Body String body) {
            'good' + body
        }

        @Get(value = '/test-param{?foo}', processes = MediaType.TEXT_PLAIN)
        String search(@QueryValue String foo) {
            'get:' + foo
        }

        @Post(value = '/empty-body', processes = MediaType.TEXT_PLAIN)
        HttpResponse emptyBody(@Body String body) {
            return HttpResponse.noContent()
        }

        @Get(value = "/byte-array", produces = MediaType.APPLICATION_OCTET_STREAM)
        HttpResponse<byte[]> byteArray() {
            String helloWorld = "Hello World"
            byte[] byteArr = helloWorld.getBytes(StandardCharsets.UTF_8)
            return HttpResponse.ok(byteArr)
        }
    }
}
