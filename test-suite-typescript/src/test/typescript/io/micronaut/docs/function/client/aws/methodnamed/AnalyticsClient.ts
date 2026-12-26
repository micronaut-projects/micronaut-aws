//tag::clazz[]
import { FunctionClient } from "java:io.micronaut.function.client";
import { provided } from "micronaut";

@FunctionClient
export abstract class AnalyticsClient {

    analytics(productId: string): Promise<string> {
        return provided();
    }
}
//end::clazz[]
