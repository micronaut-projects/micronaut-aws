package io.micronaut.docs.aws.sdk.v2

import io.micronaut.aws.sdk.v2.service.AWSServiceConfiguration
import io.micronaut.aws.sdk.v2.service.AwsClientFactory
import io.micronaut.aws.ua.UserAgentProvider
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import jakarta.inject.Named
import jakarta.inject.Singleton
import org.jspecify.annotations.Nullable
import software.amazon.awssdk.auth.credentials.AwsCredentialsProviderChain
import software.amazon.awssdk.http.SdkHttpClient
import software.amazon.awssdk.http.async.SdkAsyncHttpClient
import software.amazon.awssdk.regions.providers.AwsRegionProviderChain
import software.amazon.awssdk.services.rekognition.RekognitionAsyncClient
import software.amazon.awssdk.services.rekognition.RekognitionAsyncClientBuilder
import software.amazon.awssdk.services.rekognition.RekognitionClient
import software.amazon.awssdk.services.rekognition.RekognitionClientBuilder

@Requires(property = "spec.name", value = "AwsClientFactoryTest")
//tag::class[]
/**
 * @param credentialsProvider     The credentials provider
 * @param regionProvider          The region provider
 * @param userAgentProvider       User-Agent provider
 * @param awsServiceConfiguration AWS Service Configuration
 */
@Factory
class RekognitionClientFactory(
  credentialsProvider: AwsCredentialsProviderChain,
  regionProvider: AwsRegionProviderChain,
  @Nullable userAgentProvider: UserAgentProvider,
  @Nullable @Named(RekognitionClient.SERVICE_NAME) awsServiceConfiguration: AWSServiceConfiguration
) extends AwsClientFactory[RekognitionClientBuilder, RekognitionAsyncClientBuilder, RekognitionClient, RekognitionAsyncClient](
  credentialsProvider, regionProvider, userAgentProvider, awsServiceConfiguration
):

  // Sync client
  override protected def createSyncBuilder(): RekognitionClientBuilder = // <1>
    RekognitionClient.builder()

  @Singleton
  override def syncBuilder(httpClient: SdkHttpClient): RekognitionClientBuilder = // <2>
    super.syncBuilder(httpClient)

  @Bean(preDestroy = "close")
  override def syncClient(builder: RekognitionClientBuilder): RekognitionClient = // <3>
    super.syncClient(builder)

  // Async client
  override protected def createAsyncBuilder(): RekognitionAsyncClientBuilder = // <1>
    RekognitionAsyncClient.builder()

  @Singleton
  @Requires(beans = Array(classOf[SdkAsyncHttpClient]))
  override def asyncBuilder(httpClient: SdkAsyncHttpClient): RekognitionAsyncClientBuilder = // <2>
    super.asyncBuilder(httpClient)

  @Bean(preDestroy = "close")
  @Requires(beans = Array(classOf[SdkAsyncHttpClient]))
  override def asyncClient(builder: RekognitionAsyncClientBuilder): RekognitionAsyncClient = // <3>
    super.asyncClient(builder)
//end::class[]
