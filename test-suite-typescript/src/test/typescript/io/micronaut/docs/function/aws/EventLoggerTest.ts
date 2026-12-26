import { LocalFunctionRegistry } from "java:io.micronaut.function";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { EventLogger } from "./EventLogger";

@MicronautTest({ startApplication: false })
export class EventLoggerTest {
    @Inject private readonly functionRegistry!: LocalFunctionRegistry;

    @Inject private readonly eventLogger!: EventLogger;

    @Test
    registersTheFunctionBeanAsAConsumer(): void {
        const consumer = this.functionRegistry.findConsumer("eventlogger");

        Assertions.assertTrue(consumer.isPresent());
        Assertions.assertEquals("accept", consumer.get().getMethodName());

        this.eventLogger.accept("hello");
    }
}
