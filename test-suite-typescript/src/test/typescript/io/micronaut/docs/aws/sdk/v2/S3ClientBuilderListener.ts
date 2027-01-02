import { Requires } from "java:io.micronaut.context.annotation";
import { BeanCreatedEvent, BeanCreatedEventListener } from "java:io.micronaut.context.event";
import { Singleton } from "java:jakarta.inject";
import { ClientOverrideConfiguration } from "java:software.amazon.awssdk.core.client.config";
import { RetryMode } from "java:software.amazon.awssdk.core.retry";
import { S3ClientBuilder } from "java:software.amazon.awssdk.services.s3";

@Requires({ property: "spec.name", value: "S3ClientBuilderTest" })
//tag::listener[]
@Singleton
export class S3ClientBuilderListener implements BeanCreatedEventListener<S3ClientBuilder> {

    onCreated(event: BeanCreatedEvent<S3ClientBuilder>): S3ClientBuilder {
        const builder = event.getBean();
        builder.overrideConfiguration(ClientOverrideConfiguration.builder().retryPolicy(RetryMode.LEGACY).build());

        return builder;
    }
}
//end::listener[]
