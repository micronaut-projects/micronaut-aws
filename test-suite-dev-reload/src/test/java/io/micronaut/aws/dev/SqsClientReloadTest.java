package io.micronaut.aws.dev;

import io.micronaut.context.ApplicationContext;
import io.micronaut.dev.tck.ReloadHarness;
import io.micronaut.dev.tck.ReloadTck;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.localstack.LocalStackContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProviderChain;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.http.async.SdkAsyncHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sqs.SqsClient;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs an application using the {@link SqsClient} of micronaut-aws through the development runtime, against
 * LocalStack, and edits it. The client, which no longer holds the environment through its credentials and region
 * providers, is the same instance after a restart; a change under {@code aws} releases it, while the SDK HTTP client,
 * whose own configuration did not change, is kept for the new client. Nothing of a retired generation stays
 * reachable.
 */
class SqsClientReloadTest {

    private static final String PROBE = """
        package example;

        import jakarta.inject.Singleton;
        import software.amazon.awssdk.services.sqs.SqsClient;
        import software.amazon.awssdk.services.sqs.model.CreateQueueRequest;

        @Singleton
        public class Probe {
            private final SqsClient client;

            public Probe(SqsClient client) {
                this.client = client;
            }

            public String createQueue(String name) {
                return "%s " + client.createQueue(CreateQueueRequest.builder().queueName(name).build()).queueUrl();
            }
        }
        """;

    private static final String BUILDER_LISTENER = """
        package example;

        import io.micronaut.context.event.BeanCreatedEvent;
        import io.micronaut.context.event.BeanCreatedEventListener;
        import jakarta.inject.Singleton;
        import software.amazon.awssdk.services.sqs.SqsClientBuilder;

        @Singleton
        public class BuilderListener implements BeanCreatedEventListener<SqsClientBuilder> {
            @Override
            public SqsClientBuilder onCreated(BeanCreatedEvent<SqsClientBuilder> event) {
                return event.getBean().overrideConfiguration(configuration -> configuration.putHeader("x-generation", "%s"));
            }
        }
        """;

    private static final String CONDITIONAL_BUILDER_LISTENER = """
        package example;

        import io.micronaut.context.annotation.Requires;
        import io.micronaut.context.event.BeanCreatedEvent;
        import io.micronaut.context.event.BeanCreatedEventListener;
        import jakarta.inject.Singleton;
        import software.amazon.awssdk.services.sqs.SqsClientBuilder;

        @Singleton
        @Requires(property = "feature.enabled", value = "true")
        public class FeatureListener implements BeanCreatedEventListener<SqsClientBuilder> {
            @Override
            public SqsClientBuilder onCreated(BeanCreatedEvent<SqsClientBuilder> event) {
                return event.getBean().overrideConfiguration(configuration -> configuration.putHeader("x-generation", "feature"));
            }
        }
        """;

    private static final String MARKER = """
        package example;

        import jakarta.inject.Singleton;

        @Singleton
        public class Marker {
        }
        """;

    private static final String MARKER_INTERFACE = """
        package example;

        public interface Marker {
        }
        """;

    private static final String MARKER_IMPLEMENTATION = """
        package example;

        import jakarta.inject.Singleton;

        @Singleton
        public class MarkerBean implements Marker {
        }
        """;

    private static final String MARKER_LISTENER = """
        package example;

        import io.micronaut.context.annotation.Requires;
        import io.micronaut.context.event.BeanCreatedEvent;
        import io.micronaut.context.event.BeanCreatedEventListener;
        import jakarta.inject.Singleton;
        import software.amazon.awssdk.services.sqs.SqsClientBuilder;

        @Singleton
        @Requires(beans = Marker.class)
        public class MarkerListener implements BeanCreatedEventListener<SqsClientBuilder> {
            @Override
            public SqsClientBuilder onCreated(BeanCreatedEvent<SqsClientBuilder> event) {
                return event.getBean().overrideConfiguration(configuration -> configuration.putHeader("x-generation", "marker"));
            }
        }
        """;

    private static final String LISTENER_HOLDER = """
        package example;

        import io.micronaut.context.event.BeanCreatedEventListener;
        import software.amazon.awssdk.services.sqs.SqsClientBuilder;

        public class ListenerHolder {
            // a field of a listener type, in a class that is no bean: no listener of the context
            BeanCreatedEventListener<SqsClientBuilder> listener;

            public String name() {
                return "%s";
            }
        }
        """;

    private static LocalStackContainer localStack;

    @TempDir
    Path project;

    @AfterAll
    static void stopLocalStack() {
        if (localStack != null) {
            localStack.stop();
        }
    }

    @Test
    void aRestartKeepsTheClientAndAChangeUnderAwsReleasesIt() throws Exception {
        LocalStackContainer localStack = localStack();
        Map<String, String> properties = new LinkedHashMap<>();
        properties.put("aws.region", localStack.getRegion());
        properties.put("aws.access-key-id", localStack.getAccessKey());
        properties.put("aws.secret-key", localStack.getSecretKey());
        properties.put("aws.services.sqs.endpoint-override", localStack.getEndpoint().toString());
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            properties.forEach(harness::property);
            harness.source("example.Probe", PROBE.formatted("first"));
            harness.start();
            assertTrue(createQueue(harness.context(), "dev-reload-one").startsWith("first "));
            SqsClient client = harness.context().getBean(SqsClient.class);
            SdkHttpClient httpClient = harness.context().getBean(SdkHttpClient.class);

            // a class changed: the application restarts, and the client is adopted by the new generation
            harness.source("example.Probe", PROBE.formatted("second"));
            harness.reload();
            assertEquals(2, harness.generation());
            ReloadTck.assertRetained(harness, client);
            assertSame(client, harness.context().getBean(SqsClient.class));
            assertTrue(createQueue(harness.context(), "dev-reload-two").startsWith("second "));

            // the region changes, together with a class: the client is made again, from the new region, on the
            // HTTP client that was kept
            StringBuilder changed = new StringBuilder();
            properties.forEach((key, value) -> {
                if (!key.equals("aws.region")) {
                    changed.append(key).append('=').append(value).append('\n');
                }
            });
            changed.append("aws.region=eu-west-1\n");
            harness.resource("application.properties", changed.toString());
            harness.source("example.Probe", PROBE.formatted("third"));
            harness.reload();
            assertEquals(3, harness.generation());
            SqsClient released = harness.context().getBean(SqsClient.class);
            assertNotSame(client, released, "a change under aws releases the client");
            assertEquals(Region.EU_WEST_1, released.serviceClientConfiguration().region());
            ReloadTck.assertRetained(harness, httpClient);
            assertTrue(createQueue(harness.context(), "dev-reload-three").startsWith("third "));
            client = null;
            released = null;
            httpClient = null;

            ReloadTck.assertRetiredGenerationsCollected(harness);
        }
    }

    @Test
    void aChangeOfTheRegionAloneMakesTheClientAgain() throws Exception {
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.property("aws.region", "us-east-1");
            harness.property("aws.access-key-id", "first");
            harness.property("aws.secret-key", "secret");
            harness.source("example.Probe", PROBE.formatted("first"));
            harness.start();
            SqsClient client = harness.context().getBean(SqsClient.class);
            SdkHttpClient httpClient = harness.context().getBean(SdkHttpClient.class);
            assertEquals(Region.US_EAST_1, client.serviceClientConfiguration().region());

            // no class changed: the providers copied the region, which binding the configuration again in place does
            // not reach
            harness.resource("application.properties", properties("eu-west-1", "first"));
            harness.reload();
            assertEquals(2, harness.generation(), "a change under aws restarts the application");
            SqsClient released = harness.context().getBean(SqsClient.class);
            assertNotSame(client, released, "a change under aws releases the client");
            assertEquals(Region.EU_WEST_1, released.serviceClientConfiguration().region());
            ReloadTck.assertRetained(harness, httpClient);
            client = null;
            released = null;
            httpClient = null;

            ReloadTck.assertRetiredGenerationsCollected(harness);
        }
    }

    @Test
    void aChangeOfTheCredentialsAloneIsKeptByALaterChangeOfAClass() throws Exception {
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.property("aws.region", "us-east-1");
            harness.property("aws.access-key-id", "first");
            harness.property("aws.secret-key", "secret");
            harness.source("example.Probe", PROBE.formatted("first"));
            harness.start();
            SqsClient client = harness.context().getBean(SqsClient.class);
            assertEquals("first", accessKeyId(harness.context()));

            harness.resource("application.properties", properties("us-east-1", "second"));
            harness.reload();
            assertEquals("second", accessKeyId(harness.context()));

            // the restart for the class knows of no change under aws: it must not bring the old credentials back
            harness.source("example.Probe", PROBE.formatted("second"));
            harness.reload();
            assertEquals("second", accessKeyId(harness.context()));
            assertNotSame(client, harness.context().getBean(SqsClient.class));
            client = null;

            ReloadTck.assertRetiredGenerationsCollected(harness);
        }
    }

    @Test
    void theHttpClientsKeptByARestartAreReleasedByALaterChangeOfTheirConfiguration() throws Exception {
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.property("aws.region", "us-east-1");
            harness.property("aws.access-key-id", "first");
            harness.property("aws.secret-key", "secret");
            harness.source("example.Probe", PROBE.formatted("first"));
            harness.start();
            SqsClient client = harness.context().getBean(SqsClient.class);
            SdkHttpClient httpClient = harness.context().getBean(SdkHttpClient.class);
            SdkAsyncHttpClient asyncHttpClient = harness.context().getBean(SdkAsyncHttpClient.class);

            harness.source("example.Probe", PROBE.formatted("second"));
            harness.reload();
            assertEquals(2, harness.generation());
            ReloadTck.assertRetained(harness, client);
            ReloadTck.assertRetained(harness, httpClient);
            ReloadTck.assertRetained(harness, asyncHttpClient);

            // the second generation adopted the HTTP clients, and did not make them from their configuration
            harness.resource("application.properties", properties("us-east-1", "first")
                + "aws.apache-client.socket-timeout=15s\n"
                + "aws.netty-client.read-timeout=15s\n");
            harness.source("example.Probe", PROBE.formatted("third"));
            harness.reload();
            assertEquals(3, harness.generation());
            assertNotSame(httpClient, harness.context().getBean(SdkHttpClient.class), "a change of its configuration releases the HTTP client");
            assertNotSame(asyncHttpClient, harness.context().getBean(SdkAsyncHttpClient.class), "a change of its configuration releases the asynchronous HTTP client");
            assertNotSame(client, harness.context().getBean(SqsClient.class));
            client = null;
            httpClient = null;
            asyncHttpClient = null;

            ReloadTck.assertRetiredGenerationsCollected(harness);
        }
    }

    @Test
    void aClientWhoseBuilderAListenerOfTheApplicationCustomizesIsMadeAgain() throws Exception {
        LocalStackContainer localStack = localStack();
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.property("aws.region", localStack.getRegion());
            harness.property("aws.access-key-id", localStack.getAccessKey());
            harness.property("aws.secret-key", localStack.getSecretKey());
            harness.property("aws.services.sqs.endpoint-override", localStack.getEndpoint().toString());
            harness.source("example.Probe", PROBE.formatted("first"));
            harness.source("example.BuilderListener", BUILDER_LISTENER.formatted("first"));
            harness.start();
            assertTrue(createQueue(harness.context(), "dev-reload-listener-one").startsWith("first "));
            SqsClient client = harness.context().getBean(SqsClient.class);

            // what the listener gave the builder is not injected: the client is made again, from the builder the next
            // generation's listener customizes
            harness.source("example.Probe", PROBE.formatted("second"));
            harness.source("example.BuilderListener", BUILDER_LISTENER.formatted("second"));
            harness.reload();
            assertEquals(2, harness.generation());
            SqsClient rebuilt = harness.context().getBean(SqsClient.class);
            assertNotSame(client, rebuilt, "a client made from a builder a listener of the application customizes is not retained");
            assertEquals(List.of("second"), generationHeader(rebuilt));
            assertTrue(createQueue(harness.context(), "dev-reload-listener-two").startsWith("second "));
            client = null;
            rebuilt = null;

            ReloadTck.assertRetiredGenerationsCollected(harness);
        }
    }

    @Test
    void aClientIsMadeAgainWhenTheNextGenerationAddsAListenerOfItsBuilder() throws Exception {
        LocalStackContainer localStack = localStack();
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.property("aws.region", localStack.getRegion());
            harness.property("aws.access-key-id", localStack.getAccessKey());
            harness.property("aws.secret-key", localStack.getSecretKey());
            harness.property("aws.services.sqs.endpoint-override", localStack.getEndpoint().toString());
            harness.source("example.Probe", PROBE.formatted("first"));
            harness.start();
            assertTrue(createQueue(harness.context(), "dev-reload-added-listener-one").startsWith("first "));
            SqsClient client = harness.context().getBean(SqsClient.class);
            assertEquals(List.of(), generationHeader(client));

            // the stopping context has no listener of the builder, the next generation does: the client is not adopted,
            // and the next one is built from the builder the new listener customizes
            harness.source("example.Probe", PROBE.formatted("second"));
            harness.source("example.BuilderListener", BUILDER_LISTENER.formatted("second"));
            harness.reload();
            assertEquals(2, harness.generation());
            SqsClient rebuilt = harness.context().getBean(SqsClient.class);
            assertNotSame(client, rebuilt, "a client whose builder a listener of the next generation customizes is not retained");
            assertEquals(List.of("second"), generationHeader(rebuilt));
            assertTrue(createQueue(harness.context(), "dev-reload-added-listener-two").startsWith("second "));
            client = null;
            rebuilt = null;

            ReloadTck.assertRetiredGenerationsCollected(harness);
        }
    }

    @Test
    void aClientIsMadeAgainWhenAChangeOfConfigurationEnablesAListenerOfItsBuilder() throws Exception {
        LocalStackContainer localStack = localStack();
        String aws = "aws.region=" + localStack.getRegion() + '\n'
            + "aws.access-key-id=" + localStack.getAccessKey() + '\n'
            + "aws.secret-key=" + localStack.getSecretKey() + '\n'
            + "aws.services.sqs.endpoint-override=" + localStack.getEndpoint() + '\n';
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            // the harness writes application.properties from its properties when it starts, and leaves it to the
            // test afterwards
            harness.property("aws.region", localStack.getRegion());
            harness.property("aws.access-key-id", localStack.getAccessKey());
            harness.property("aws.secret-key", localStack.getSecretKey());
            harness.property("aws.services.sqs.endpoint-override", localStack.getEndpoint().toString());
            harness.property("feature.enabled", "false");
            harness.source("example.Probe", PROBE.formatted("first"));
            harness.source("example.FeatureListener", CONDITIONAL_BUILDER_LISTENER);
            harness.start();
            assertTrue(createQueue(harness.context(), "dev-reload-enabled-listener-one").startsWith("first "));
            SqsClient client = harness.context().getBean(SqsClient.class);
            assertEquals(List.of(), generationHeader(client));

            // the listener, unchanged, is disabled in the first generation and enabled in the next one by a property
            // outside aws, which the stopping context evaluates its condition against: the client is not adopted, and
            // the next one is built from the builder the listener customizes
            harness.resource("application.properties", aws + "feature.enabled=true\n");
            harness.source("example.Probe", PROBE.formatted("second"));
            harness.reload();
            assertEquals(2, harness.generation());
            SqsClient rebuilt = harness.context().getBean(SqsClient.class);
            assertNotSame(client, rebuilt, "a client whose builder a listener the next context enables customizes is not retained");
            assertEquals(List.of("feature"), generationHeader(rebuilt));
            assertTrue(createQueue(harness.context(), "dev-reload-enabled-listener-two").startsWith("second "));
            client = null;
            rebuilt = null;

            ReloadTck.assertRetiredGenerationsCollected(harness);
        }
    }

    @Test
    void aListenerOfItsBuilderThatTheNextGenerationAddsDisabledKeepsTheClient() throws Exception {
        LocalStackContainer localStack = localStack();
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.property("aws.region", localStack.getRegion());
            harness.property("aws.access-key-id", localStack.getAccessKey());
            harness.property("aws.secret-key", localStack.getSecretKey());
            harness.property("aws.services.sqs.endpoint-override", localStack.getEndpoint().toString());
            harness.property("feature.enabled", "false");
            harness.source("example.Probe", PROBE.formatted("first"));
            harness.start();
            assertTrue(createQueue(harness.context(), "dev-reload-disabled-listener-one").startsWith("first "));
            SqsClient client = harness.context().getBean(SqsClient.class);

            // the added listener's condition does not hold in the next generation, which never creates it: the client
            // is adopted
            harness.source("example.FeatureListener", CONDITIONAL_BUILDER_LISTENER);
            harness.reload();
            assertEquals(2, harness.generation());
            ReloadTck.assertRetained(harness, client);
            assertSame(client, harness.context().getBean(SqsClient.class));
            assertEquals(List.of(), generationHeader(client));
            assertTrue(createQueue(harness.context(), "dev-reload-disabled-listener-two").startsWith("first "));
            client = null;

            ReloadTck.assertRetiredGenerationsCollected(harness);
        }
    }

    @Test
    void aClientIsMadeAgainWhenTheNextGenerationAddsAListenerRequiringABeanItAlsoAdds() throws Exception {
        LocalStackContainer localStack = localStack();
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.property("aws.region", localStack.getRegion());
            harness.property("aws.access-key-id", localStack.getAccessKey());
            harness.property("aws.secret-key", localStack.getSecretKey());
            harness.property("aws.services.sqs.endpoint-override", localStack.getEndpoint().toString());
            harness.source("example.Probe", PROBE.formatted("first"));
            harness.start();
            assertTrue(createQueue(harness.context(), "dev-reload-marker-listener-one").startsWith("first "));
            SqsClient client = harness.context().getBean(SqsClient.class);

            // the listener requires a bean that the stopping context lacks and the next one has: its condition is not
            // settled before the next context starts, so the client is made again
            harness.source("example.Marker", MARKER);
            harness.source("example.MarkerListener", MARKER_LISTENER);
            harness.reload();
            assertEquals(2, harness.generation());
            SqsClient rebuilt = harness.context().getBean(SqsClient.class);
            assertNotSame(client, rebuilt, "a client whose builder a listener of the next generation may customize is not retained");
            assertEquals(List.of("marker"), generationHeader(rebuilt));
            assertTrue(createQueue(harness.context(), "dev-reload-marker-listener-two").startsWith("first "));
            client = null;
            rebuilt = null;

            ReloadTck.assertRetiredGenerationsCollected(harness);
        }
    }

    @Test
    void aClientIsMadeAgainWhenTheNextGenerationAddsTheBeanAnUnchangedListenerRequires() throws Exception {
        LocalStackContainer localStack = localStack();
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.property("aws.region", localStack.getRegion());
            harness.property("aws.access-key-id", localStack.getAccessKey());
            harness.property("aws.secret-key", localStack.getSecretKey());
            harness.property("aws.services.sqs.endpoint-override", localStack.getEndpoint().toString());
            harness.source("example.Probe", PROBE.formatted("first"));
            harness.source("example.Marker", MARKER_INTERFACE);
            harness.source("example.MarkerListener", MARKER_LISTENER);
            harness.start();
            assertTrue(createQueue(harness.context(), "dev-reload-required-bean-one").startsWith("first "));
            SqsClient client = harness.context().getBean(SqsClient.class);
            assertEquals(List.of(), generationHeader(client));

            // the stopping context disabled the listener, whose definition does not change, for the lack of a Marker:
            // the bean the next generation adds enables it, so the client is made again
            harness.source("example.MarkerBean", MARKER_IMPLEMENTATION);
            harness.reload();
            assertEquals(2, harness.generation());
            SqsClient rebuilt = harness.context().getBean(SqsClient.class);
            assertNotSame(client, rebuilt, "a client whose builder an unchanged listener may customize in the next generation is not retained");
            assertEquals(List.of("marker"), generationHeader(rebuilt));
            assertTrue(createQueue(harness.context(), "dev-reload-required-bean-two").startsWith("first "));
            client = null;
            rebuilt = null;

            ReloadTck.assertRetiredGenerationsCollected(harness);
        }
    }

    @Test
    void aChangedClassHoldingAListenerTypedFieldKeepsTheClient() throws Exception {
        LocalStackContainer localStack = localStack();
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.property("aws.region", localStack.getRegion());
            harness.property("aws.access-key-id", localStack.getAccessKey());
            harness.property("aws.secret-key", localStack.getSecretKey());
            harness.property("aws.services.sqs.endpoint-override", localStack.getEndpoint().toString());
            harness.source("example.Probe", PROBE.formatted("first"));
            harness.source("example.ListenerHolder", LISTENER_HOLDER.formatted("first"));
            harness.start();
            assertTrue(createQueue(harness.context(), "dev-reload-holder-one").startsWith("first "));
            SqsClient client = harness.context().getBean(SqsClient.class);

            // the changed class stores a listener but defines none: the client is adopted
            harness.source("example.ListenerHolder", LISTENER_HOLDER.formatted("second"));
            harness.reload();
            assertEquals(2, harness.generation());
            ReloadTck.assertRetained(harness, client);
            assertSame(client, harness.context().getBean(SqsClient.class));
            assertTrue(createQueue(harness.context(), "dev-reload-holder-two").startsWith("first "));
            client = null;

            ReloadTck.assertRetiredGenerationsCollected(harness);
        }
    }

    private static String properties(String region, String accessKeyId) {
        return "aws.region=" + region + '\n'
            + "aws.access-key-id=" + accessKeyId + '\n'
            + "aws.secret-key=secret\n";
    }

    private static String accessKeyId(ApplicationContext context) {
        return context.getBean(AwsCredentialsProviderChain.class).resolveCredentials().accessKeyId();
    }

    private static List<String> generationHeader(SqsClient client) {
        return client.serviceClientConfiguration().overrideConfiguration().headers().getOrDefault("x-generation", List.of());
    }

    private static String createQueue(ApplicationContext context, String name) {
        try {
            Class<?> type = Class.forName("example.Probe", true, context.getClassLoader());
            return (String) type.getMethod("createQueue", String.class).invoke(context.getBean(type), name);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("Cannot call the probe of the application", e);
        }
    }

    private static synchronized LocalStackContainer localStack() {
        if (localStack == null) {
            localStack = new LocalStackContainer(DockerImageName.parse("localstack/localstack:4.14.0"))
                .withServices(LocalStackContainer.Service.SQS)
                .waitingFor(Wait.forHttp("/_localstack/health").forStatusCode(200));
            // SQS needs no Docker socket, which LocalStack mounts for other services and which Podman cannot mount
            localStack.setBinds(new ArrayList<>());
            localStack.start();
        }
        return localStack;
    }
}
