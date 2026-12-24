// Remove this file once the type declarations of Micronaut Core have the members that a class of a library inherits from
// another package. Until then, the builders of AmazonS3Factory and S3ClientBuilderListener lack some of their methods
// where no source imports these packages.
import type { AwsClientBuilder } from "java:com.amazonaws.client.builder";
import type { SdkClientBuilder } from "java:software.amazon.awssdk.core.client.builder";

export type AwsSdkBuilders = AwsClientBuilder | SdkClientBuilder;
