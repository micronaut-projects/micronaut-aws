import { ApplicationContext } from "java:io.micronaut.context";
import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { RetryMode } from "java:software.amazon.awssdk.core.retry";
import { S3ClientBuilder } from "java:software.amazon.awssdk.services.s3";

@Property({ name: "spec.name", value: "S3ClientBuilderTest" })
@MicronautTest({ startApplication: false })
export class S3ClientBuilderTest {
    @Inject private readonly applicationContext!: ApplicationContext;

    @Test
    customizesTheBuilder(): void {
        const builder = this.applicationContext.getBean(S3ClientBuilder);

        const retryPolicy = builder.overrideConfiguration().retryPolicy();
        Assertions.assertTrue(retryPolicy.isPresent());
        Assertions.assertEquals(RetryMode.LEGACY, retryPolicy.get().retryMode());
    }
}
