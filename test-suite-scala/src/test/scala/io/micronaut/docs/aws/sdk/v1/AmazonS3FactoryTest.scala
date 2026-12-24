package io.micronaut.docs.aws.sdk.v1

import com.amazonaws.services.s3.AmazonS3
import io.micronaut.context.annotation.Property
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

import java.time.Instant
import java.util.Date
import scala.compiletime.uninitialized

@Property(name = "aws.access-key-id", value = "XXXX")
@Property(name = "aws.secret-key", value = "YYYY")
@MicronautTest(startApplication = false)
class AmazonS3FactoryTest:

  @Inject
  var amazonS3: AmazonS3 = uninitialized

  @Test
  def s3ClientUsesTheCredentialsOfTheMicronautEnvironment(): Unit =
    assertEquals("us-east-1", amazonS3.getRegionName)

    // The client signs the URL with its own credentials and does not call AWS
    val url = amazonS3.generatePresignedUrl("bucket", "key", Date.from(Instant.now().plusSeconds(60)))
    assertTrue(url.getQuery.contains("X-Amz-Credential=XXXX%2F"), "The URL is not signed with the configured access key")
