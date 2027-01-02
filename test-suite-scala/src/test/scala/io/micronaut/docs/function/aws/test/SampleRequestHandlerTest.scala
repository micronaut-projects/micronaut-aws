package io.micronaut.docs.function.aws.test

import io.micronaut.docs.function.aws.StubContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SampleRequestHandlerTest:

  // AWS Lambda creates the handler with this constructor
  @Test
  def noArgumentConstructorStartsTheApplicationContext(): Unit =
    val handler = SampleRequestHandler()
    assertEquals("Hello world", handler.handleRequest("world", StubContext("sample")))
    handler.close()
