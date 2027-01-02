//tag::clazz[]
import { ApplicationContext } from "java:io.micronaut.context";
import { SampleRequestHandler } from "java:io.micronaut.docs.function.aws.test";
import { MicronautLambdaTest } from "java:io.micronaut.function.aws.test.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautLambdaTest
export class RequestHandlerTest {
    @Inject private readonly context!: ApplicationContext;

    @Test
    testHandler(): void {
        const sampleRequestHandler = new SampleRequestHandler(this.context);
        Assertions.assertEquals("Hello world", sampleRequestHandler.execute("world"));
    }
}
//end::clazz[]
