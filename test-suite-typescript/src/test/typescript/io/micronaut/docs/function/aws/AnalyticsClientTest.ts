import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { AnalyticsClient as AtNamedAnalyticsClient } from "../client/aws/atnamed/AnalyticsClient";
import { AnalyticsClient as MethodNamedAnalyticsClient } from "../client/aws/methodnamed/AnalyticsClient";

// The name of the Lambda function comes from application.yml, the answer from MockLambdaAsyncClient in src/test/java
@Property({ name: "spec.name", value: "AnalyticsClientTest" })
@MicronautTest({ startApplication: false })
export class AnalyticsClientTest {
    @Inject private readonly atNamed!: AtNamedAnalyticsClient;

    @Inject private readonly methodNamed!: MethodNamedAnalyticsClient;

    @Test
    async invokesTheFunctionOfTheNamedAnnotation(): Promise<void> {
        Assertions.assertEquals("AwsLambdaFunctionName received book", await this.atNamed.visit("book"));
    }

    @Test
    async invokesTheFunctionOfTheMethodName(): Promise<void> {
        Assertions.assertEquals("AwsLambdaFunctionName received book", await this.methodNamed.analytics("book"));
    }
}
