//tag::clazz[]
import { AmazonS3, AmazonS3ClientBuilder } from "java:com.amazonaws.services.s3";
import { EnvironmentAWSCredentialsProvider } from "java:io.micronaut.aws.sdk.v1";
import { Bean, Factory } from "java:io.micronaut.context.annotation";
import { Environment } from "java:io.micronaut.context.env";
import { Singleton } from "java:jakarta.inject";

@Factory
export class AmazonS3Factory {

    @Singleton
    @Bean({ preDestroy: "shutdown" })
    amazonS3(environment: Environment): AmazonS3 {
        const amazonS3ClientBuilder = AmazonS3ClientBuilder.standard();
        amazonS3ClientBuilder.setCredentials(new EnvironmentAWSCredentialsProvider(environment)); // <1>
        return amazonS3ClientBuilder.build();
    }
}
//end::clazz[]
