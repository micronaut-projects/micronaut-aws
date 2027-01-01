package io.micronaut.function.aws.proxy.payload2;

import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyResponseEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPResponse;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.util.StringUtils;
import io.micronaut.function.aws.proxy.MockLambdaContext;
import io.micronaut.function.aws.proxy.payload1.ApiGatewayProxyRequestEventFunction;
import io.micronaut.core.bind.ArgumentBinder;
import io.micronaut.core.convert.ConversionContext;
import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MediaType;
import io.micronaut.http.bind.binders.PendingRequestBindingResult;
import io.micronaut.http.annotation.Consumes;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Put;
import io.micronaut.http.multipart.CompletedFileUpload;
import io.micronaut.json.JsonMapper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LambdaCompletedFileUploadBinderTest {

    private static final String SPEC_NAME = "LambdaCompletedFileUploadBinderTest";
    private static final String PATH = "/upload";

    // A 1x1 PNG, including bytes that are not valid UTF-8 and a CRLF sequence
    private static final byte[] PNG = {
        (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 0, 0, 0, 0x0d, 'I', 'H', 'D', 'R',
        0, 0, 0, 1, 0, 0, 0, 1, 8, 6, 0, 0, 0, 0x1f, 0x15, (byte) 0xc4, (byte) 0x89, (byte) 0xff, (byte) 0xfe
    };

    @Test
    void bindsBinaryFilePart() throws IOException {
        byte[] body = multipart("test-boundary",
            "--test-boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"avatar.png\"\r\n"
                + "Content-Type: image/png\r\n\r\n", PNG, "\r\n--test-boundary--\r\n");
        APIGatewayV2HTTPResponse response = execute("multipart/form-data; boundary=test-boundary", body, Map.of());
        assertEquals(200, response.getStatusCode(), response.getBody());
        assertEquals("avatar.png:image/png:" + Base64.getEncoder().encodeToString(PNG), response.getBody());
    }

    @Test
    void bindsWithQuotedBoundaryOtherPartsAndDelimiterOfOtherBoundary() throws IOException {
        byte[] content = "before\r\n--other-boundary\r\nafter".getBytes(StandardCharsets.US_ASCII);
        byte[] body = multipart("test-boundary",
            "preamble\r\n--test-boundary\r\nContent-Disposition: form-data; name=\"other\"\r\n\r\nignored\r\n"
                + "--test-boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"a;b.png\"\r\n"
                + "Content-Type: image/png\r\n\r\n", content, "\r\n--test-boundary--\r\nepilogue");
        APIGatewayV2HTTPResponse response = execute("multipart/form-data; boundary=\"test-boundary\"", body, Map.of());
        assertEquals(200, response.getStatusCode(), response.getBody());
        assertEquals("a;b.png:image/png:" + Base64.getEncoder().encodeToString(content), response.getBody());
    }

    @Test
    void bindsEmptyFile() throws IOException {
        byte[] body = multipart("b",
            "--b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"empty.png\"\r\n\r\n", new byte[0], "\r\n--b--\r\n");
        APIGatewayV2HTTPResponse response = execute("multipart/form-data; boundary=b", body, Map.of());
        assertEquals(200, response.getStatusCode(), response.getBody());
        assertEquals("empty.png:null:", response.getBody());
    }

    @Test
    void rejectsTruncatedBody() throws IOException {
        byte[] body = "--b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"a.png\"\r\n\r\ndata"
            .getBytes(StandardCharsets.US_ASCII);
        assertEquals(400, execute("multipart/form-data; boundary=b", body, Map.of()).getStatusCode());
    }

    @Test
    void rejectsMissingBoundary() throws IOException {
        byte[] body = multipart("b",
            "--b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"a.png\"\r\n\r\n", PNG, "\r\n--b--\r\n");
        assertEquals(400, execute("multipart/form-data", body, Map.of()).getStatusCode());
    }

    @Test
    void rejectsMissingFilePartAndFormFieldInsteadOfFile() throws IOException {
        byte[] other = multipart("b",
            "--b\r\nContent-Disposition: form-data; name=\"other\"; filename=\"a.png\"\r\n\r\n", PNG, "\r\n--b--\r\n");
        assertEquals(400, execute("multipart/form-data; boundary=b", other, Map.of()).getStatusCode());
        byte[] field = multipart("b",
            "--b\r\nContent-Disposition: form-data; name=\"file\"\r\n\r\n", PNG, "\r\n--b--\r\n");
        assertEquals(400, execute("multipart/form-data; boundary=b", field, Map.of()).getStatusCode());
    }

    @Test
    void rejectsOversizedFile() throws IOException {
        byte[] body = multipart("b",
            "--b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"a.png\"\r\n\r\n", PNG, "\r\n--b--\r\n");
        Map<String, Object> config = Map.of("micronaut.server.multipart.max-file-size", PNG.length - 1);
        assertEquals(413, execute("multipart/form-data; boundary=b", body, config).getStatusCode());
        Map<String, Object> exact = Map.of("micronaut.server.multipart.max-file-size", PNG.length);
        assertEquals(200, execute("multipart/form-data; boundary=b", body, exact).getStatusCode());
    }

    @Test
    void readsMaximumFileSizeWithUnitSuffix() throws IOException {
        // 1KB is 1024 bytes, converted from the setting like the rest of the server configuration
        Map<String, Object> config = Map.of("micronaut.server.multipart.max-file-size", "1KB");
        assertEquals(200, execute("multipart/form-data; boundary=b", fileOfSize(1024), config).getStatusCode());
        assertEquals(413, execute("multipart/form-data; boundary=b", fileOfSize(1025), config).getStatusCode());
    }

    @Test
    void bindsAnUploadOfAnotherApiGatewayAdapterWithTheBinderOfTheServer() {
        // both adapters are on the classpath: the request of payload format 1 is not a Lambda V2 event
        byte[] body = multipart("b",
            "--b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"avatar.png\"\r\n"
                + "Content-Type: image/png\r\n\r\n", PNG, "\r\n--b--\r\n");
        APIGatewayProxyRequestEvent event = new APIGatewayProxyRequestEvent();
        event.setPath(PATH);
        event.setHttpMethod("PUT");
        event.setHeaders(Map.of("Content-Type", "multipart/form-data; boundary=b"));
        event.setIsBase64Encoded(true);
        event.setBody(Base64.getEncoder().encodeToString(body));
        try (ApiGatewayProxyRequestEventFunction handler = new ApiGatewayProxyRequestEventFunction(
            ApplicationContext.builder().properties(config(Map.of())).build())) {
            APIGatewayProxyResponseEvent response = handler.handleRequest(event, new MockLambdaContext());
            assertEquals(200, response.getStatusCode(), response.getBody());
            assertEquals("avatar.png:image/png:" + Base64.getEncoder().encodeToString(PNG), response.getBody());
        }
    }

    @Test
    void theInjectedBinderPassesARequestOfAnotherApiGatewayAdapterToTheBinderOfTheServer() {
        byte[] body = multipart("b",
            "--b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"avatar.png\"\r\n"
                + "Content-Type: image/png\r\n\r\n", PNG, "\r\n--b--\r\n");
        APIGatewayProxyRequestEvent event = new APIGatewayProxyRequestEvent();
        event.setPath(PATH + "/injected");
        event.setHttpMethod("PUT");
        event.setHeaders(Map.of("Content-Type", "multipart/form-data; boundary=b"));
        event.setIsBase64Encoded(true);
        event.setBody(Base64.getEncoder().encodeToString(body));
        try (ApiGatewayProxyRequestEventFunction handler = new ApiGatewayProxyRequestEventFunction(
            ApplicationContext.builder().properties(config(Map.of())).build())) {
            APIGatewayProxyResponseEvent response = handler.handleRequest(event, new MockLambdaContext());
            // the injected binder must not refuse the request, as it is not a Lambda V2 event
            assertEquals("bound by the server", response.getBody(), response.getBody());
        }
    }

    private static byte[] fileOfSize(int size) {
        byte[] content = new byte[size];
        Arrays.fill(content, (byte) 'a');
        return multipart("b",
            "--b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"a.png\"\r\n\r\n", content, "\r\n--b--\r\n");
    }

    @Test
    void enforcesMaximumNumberOfParts() throws IOException {
        // the limits of the reader of the form decoding: at most 128 parts
        assertEquals(200, execute("multipart/form-data; boundary=b", partsThenFile(127, ""), Map.of()).getStatusCode());
        assertEquals(413, execute("multipart/form-data; boundary=b", partsThenFile(128, ""), Map.of()).getStatusCode());
    }

    @Test
    void enforcesMaximumHeaderSize() throws IOException {
        // the limits of the reader of the form decoding: at most 8192 bytes of headers per part
        String fixed = "Content-Disposition: form-data; name=\"file\"; filename=\"a.png\"\r\n";
        // the size of the headers includes the line breaks and the blank line that ends them
        String header = headerOfSize(8192 - fixed.length() - 2);
        assertEquals(200, execute("multipart/form-data; boundary=b", partsThenFile(0, header), Map.of()).getStatusCode());
        assertEquals(413, execute("multipart/form-data; boundary=b", partsThenFile(0, header + "X"), Map.of()).getStatusCode());
    }

    private static String headerOfSize(int size) {
        // "X-Padding: " + value + CRLF
        return "X-Padding: " + "a".repeat(size - "X-Padding: ".length() - 2) + "\r\n";
    }

    private static byte[] partsThenFile(int fields, String extraFileHeader) {
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < fields; i++) {
            body.append("--b\r\nContent-Disposition: form-data; name=\"f").append(i).append("\"\r\n\r\nv\r\n");
        }
        body.append("--b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"a.png\"\r\n")
            .append(extraFileHeader).append("\r\nfile\r\n--b--\r\n");
        return body.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] multipart(String boundary, String head, byte[] content, String tail) {
        byte[] h = head.getBytes(StandardCharsets.UTF_8);
        byte[] t = tail.getBytes(StandardCharsets.UTF_8);
        byte[] result = Arrays.copyOf(h, h.length + content.length + t.length);
        System.arraycopy(content, 0, result, h.length, content.length);
        System.arraycopy(t, 0, result, h.length + content.length, t.length);
        return result;
    }

    private static Map<String, Object> config(Map<String, Object> extraConfig) {
        Map<String, Object> config = new HashMap<>(extraConfig);
        config.put("micronaut.security.enabled", StringUtils.FALSE);
        config.put("spec.name", SPEC_NAME);
        return config;
    }

    private static APIGatewayV2HTTPResponse execute(String contentType, byte[] body, Map<String, Object> extraConfig) throws IOException {
        try (ApplicationContext ctx = ApplicationContext.builder().properties(config(extraConfig)).build();
             APIGatewayV2HTTPEventFunction handler = new APIGatewayV2HTTPEventFunction(ctx)) {
            String json = """
                {"version":"2.0","rawPath":"%1$s","rawQueryString":"",
                 "headers":{"content-type":"%2$s"},
                 "requestContext":{"http":{"method":"PUT","path":"%1$s"}},
                 "body":"%3$s","isBase64Encoded":true}"""
                .formatted(PATH, contentType.replace("\"", "\\\""), Base64.getEncoder().encodeToString(body));
            APIGatewayV2HTTPEvent event = ctx.getBean(JsonMapper.class).readValue(json, APIGatewayV2HTTPEvent.class);
            return handler.handleRequest(event, new MockLambdaContext());
        }
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @Controller
    static class UploadController {

        private final LambdaCompletedFileUploadBinder binder;

        UploadController(LambdaCompletedFileUploadBinder binder) {
            this.binder = binder;
        }

        @Put(PATH + "/injected")
        @Consumes(MediaType.MULTIPART_FORM_DATA)
        String injected(HttpRequest<?> request) {
            ArgumentBinder.BindingResult<CompletedFileUpload> result = binder.bind(
                ConversionContext.of(Argument.of(CompletedFileUpload.class, "file")), request);
            // the binder of the server answers with a pending result, the refusing fallback does not
            return result instanceof PendingRequestBindingResult ? "bound by the server" : "refused";
        }

        @Put(PATH)
        @Consumes(MediaType.MULTIPART_FORM_DATA)
        String upload(CompletedFileUpload file) throws IOException {
            return file.getFilename() + ":" + file.getContentType().map(MediaType::toString).orElse(null)
                + ":" + Base64.getEncoder().encodeToString(file.getBytes());
        }
    }
}
