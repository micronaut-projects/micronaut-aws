package io.micronaut.docs.function.aws

import io.micronaut.context.ApplicationContext
import io.micronaut.context.env.Environment
import io.micronaut.function.aws.MicronautRequestStreamHandler
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import scala.util.Using

@MicronautTest
class MicronautRequestStreamHandlerOverrideResolveFunctionNameTest:

  @Test
  def overridingMicronautRequestStreamHandlerResolveFunctionNameEnvironmentTakesPrecedence(): Unit =
    Using.resource(ApplicationContext.run(java.util.Map.of[String, Object]("micronaut.function.name", "capitalize"))) { context =>
      val handler = new MicronautRequestStreamHandler(context):
        override protected def resolveFunctionName(environment: Environment): String = "lowercase"
      val output = ByteArrayOutputStream()
      handler.handleRequest(ByteArrayInputStream("jOHn".getBytes), output, StubContext("uppercase"))
      assertEquals("john", output.toString)
      handler.close()
    }
