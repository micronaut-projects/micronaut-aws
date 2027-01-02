package io.micronaut.docs.aws.sdk.v2

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Property
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import software.amazon.awssdk.core.retry.RetryMode
import software.amazon.awssdk.services.s3.S3ClientBuilder

import scala.compiletime.uninitialized
import scala.jdk.OptionConverters.*

@Property(name = "spec.name", value = "S3ClientBuilderTest")
@MicronautTest(startApplication = false)
class S3ClientBuilderTest:

  @Inject
  var applicationContext: ApplicationContext = uninitialized

  @Test
  def buildersCanBeCustomised(): Unit =
    val builder = applicationContext.getBean(classOf[S3ClientBuilder])

    assertEquals(Some(RetryMode.LEGACY), builder.overrideConfiguration.retryPolicy.toScala.map(_.retryMode))
