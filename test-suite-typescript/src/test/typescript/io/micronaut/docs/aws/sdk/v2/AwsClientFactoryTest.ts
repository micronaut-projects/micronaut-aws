import { ApplicationContext } from "java:io.micronaut.context";
import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { RekognitionAsyncClient, RekognitionClient } from "java:software.amazon.awssdk.services.rekognition";

@Property({ name: "spec.name", value: "AwsClientFactoryTest" })
@MicronautTest({ startApplication: false })
export class AwsClientFactoryTest {
    @Inject private readonly applicationContext!: ApplicationContext;

    @Test
    createsSyncClients(): void {
        const client = this.applicationContext.getBean(RekognitionClient);

        Assertions.assertEquals(RekognitionClient.SERVICE_NAME, client.serviceName());
    }

    @Test
    createsAsyncClients(): void {
        const client = this.applicationContext.getBean(RekognitionAsyncClient);

        Assertions.assertEquals(RekognitionClient.SERVICE_NAME, client.serviceName());
    }
}
