package io.micronaut.docs.aws.sdk.v2

import io.micronaut.context.annotation.Requires
import io.micronaut.context.event.BeanCreatedEvent
import io.micronaut.context.event.BeanCreatedEventListener
import jakarta.inject.Singleton
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration
import software.amazon.awssdk.core.retry.RetryMode
import software.amazon.awssdk.services.s3.S3ClientBuilder

@Requires(property = "spec.name", value = "S3ClientBuilderTest")
//tag::listener[]
@Singleton
class S3ClientBuilderListener extends BeanCreatedEventListener[S3ClientBuilder]:

  override def onCreated(event: BeanCreatedEvent[S3ClientBuilder]): S3ClientBuilder =
    val builder = event.getBean
    builder.overrideConfiguration(ClientOverrideConfiguration.builder().retryPolicy(RetryMode.LEGACY).build())
    builder
//end::listener[]
