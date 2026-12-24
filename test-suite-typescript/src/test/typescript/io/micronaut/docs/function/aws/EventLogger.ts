//tag::clazz[]
import { FunctionBean } from "java:io.micronaut.function";
import { Consumer } from "java:java.util.function";
import { LoggerFactory } from "java:org.slf4j";

const LOG = LoggerFactory.getLogger("EventLogger");

@FunctionBean("eventlogger")
export class EventLogger implements Consumer.Required<string> {

    accept(input: string): void {
        LOG.info("Received: {}", input);
    }
}
//end::clazz[]
