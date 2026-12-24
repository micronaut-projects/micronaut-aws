package io.micronaut.docs.function.aws

import io.micronaut.function.aws.MicronautRequestStreamHandler
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

@MicronautTest
class ContextFunctionNameTest:

  @Test
  def contextGetFunctionNameHasPriorityOverMicronautFunctionNameProperty(): Unit =
    val handler = MicronautRequestStreamHandler()
    val output = ByteArrayOutputStream()
    handler.handleRequest(ByteArrayInputStream("jOHn".getBytes), output, StubContext("uppercase"))
    assertEquals("JOHN", output.toString)
    handler.close()
