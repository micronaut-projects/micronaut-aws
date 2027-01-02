import { AWSServiceConfiguration, AwsClientFactory } from "java:io.micronaut.aws.sdk.v2.service";
import { UserAgentProvider } from "java:io.micronaut.aws.ua";
import { Bean, Factory, Requires } from "java:io.micronaut.context.annotation";
import { Named, Singleton } from "java:jakarta.inject";
import { AwsCredentialsProviderChain } from "java:software.amazon.awssdk.auth.credentials";
import { SdkHttpClient } from "java:software.amazon.awssdk.http";
import { SdkAsyncHttpClient } from "java:software.amazon.awssdk.http.async";
import { AwsRegionProviderChain } from "java:software.amazon.awssdk.regions.providers";
import { RekognitionAsyncClient, RekognitionAsyncClientBuilder, RekognitionClient, RekognitionClientBuilder } from "java:software.amazon.awssdk.services.rekognition";

@Requires({ property: "spec.name", value: "AwsClientFactoryTest" })
//tag::class[]
@Factory
export class RekognitionClientFactory extends AwsClientFactory<RekognitionClientBuilder, RekognitionAsyncClientBuilder, RekognitionClient, RekognitionAsyncClient> {

    /**
     * @param credentialsProvider the credentials provider
     * @param regionProvider the region provider
     * @param userAgentProvider the User-Agent provider
     * @param awsServiceConfiguration the AWS service configuration
     */
    constructor(credentialsProvider: AwsCredentialsProviderChain,
                regionProvider: AwsRegionProviderChain,
                userAgentProvider: UserAgentProvider | null,
                @Named(RekognitionClient.SERVICE_NAME) awsServiceConfiguration: AWSServiceConfiguration | null) {
        super(credentialsProvider, regionProvider, userAgentProvider, awsServiceConfiguration);
    }

    // Sync client
    protected override createSyncBuilder(): RekognitionClientBuilder { // <1>
        return RekognitionClient.builder();
    }

    @Singleton
    override syncBuilder(httpClient: SdkHttpClient): RekognitionClientBuilder { // <2>
        return super.syncBuilder(httpClient);
    }

    @Bean({ preDestroy: "close" })
    override syncClient(builder: RekognitionClientBuilder): RekognitionClient { // <3>
        return super.syncClient(builder);
    }

    // Async client
    protected override createAsyncBuilder(): RekognitionAsyncClientBuilder { // <1>
        return RekognitionAsyncClient.builder();
    }

    @Singleton
    @Requires({ beans: SdkAsyncHttpClient })
    override asyncBuilder(httpClient: SdkAsyncHttpClient): RekognitionAsyncClientBuilder { // <2>
        return super.asyncBuilder(httpClient);
    }

    @Bean({ preDestroy: "close" })
    @Requires({ beans: SdkAsyncHttpClient })
    override asyncClient(builder: RekognitionAsyncClientBuilder): RekognitionAsyncClient { // <3>
        return super.asyncClient(builder);
    }
}
//end::class[]
