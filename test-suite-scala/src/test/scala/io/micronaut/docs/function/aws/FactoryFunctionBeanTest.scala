package io.micronaut.docs.function.aws

import io.micronaut.context.env.Environment
import io.micronaut.function.aws.MicronautRequestStreamHandler
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

@MicronautTest
class FactoryFunctionBeanTest:

  @Test
  def youCanCreateAFunctionBeanViaAFactory(): Unit =
    val handler = new MicronautRequestStreamHandler:
      override protected def resolveFunctionName(environment: Environment): String = "reverse"
    val output = ByteArrayOutputStream()
    handler.handleRequest(ByteArrayInputStream("jOHn".getBytes), output, StubContext(null))
    assertEquals("nHOj", output.toString)
    handler.close()
