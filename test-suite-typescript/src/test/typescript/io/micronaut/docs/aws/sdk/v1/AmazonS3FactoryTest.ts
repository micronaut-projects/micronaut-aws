import { AmazonS3 } from "java:com.amazonaws.services.s3";
import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Date as JavaDate } from "java:java.util";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "aws.access-key-id", value: "key-of-the-environment" })
@Property({ name: "aws.secret-key", value: "YYYY" })
@MicronautTest({ startApplication: false })
export class AmazonS3FactoryTest {
    @Inject private readonly amazonS3!: AmazonS3;

    // The client signs a URL without a request to AWS, and the URL names the access key
    @Test
    usesTheCredentialsOfTheMicronautEnvironment(): void {
        Assertions.assertEquals("us-east-1", this.amazonS3.getRegionName());

        const url = this.amazonS3.generatePresignedUrl("bucket", "key", new JavaDate(Date.now() + 60_000)).toString();
        Assertions.assertTrue(url.includes("key-of-the-environment"), url);
    }
}
