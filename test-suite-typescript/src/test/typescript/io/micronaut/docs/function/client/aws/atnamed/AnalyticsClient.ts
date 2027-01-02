//tag::clazz[]
import { FunctionClient } from "java:io.micronaut.function.client";
import { Named } from "java:jakarta.inject";
import { provided } from "micronaut";

@FunctionClient
export abstract class AnalyticsClient {

    @Named("analytics") // <1>
    visit(productId: string): Promise<string> {
        return provided();
    }
}
//end::clazz[]
