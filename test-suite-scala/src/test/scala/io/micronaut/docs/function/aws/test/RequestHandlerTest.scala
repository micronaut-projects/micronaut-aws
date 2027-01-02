package io.micronaut.docs.function.aws.test

//tag::clazz[]
import io.micronaut.context.ApplicationContext
import io.micronaut.function.aws.test.annotation.MicronautLambdaTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

import scala.compiletime.uninitialized

@MicronautLambdaTest
class RequestHandlerTest:

  @Inject
  var context: ApplicationContext = uninitialized

  @Test
  def testHandler(): Unit =
    val sampleRequestHandler = SampleRequestHandler(context)
    assertEquals("Hello world", sampleRequestHandler.execute("world"))
//end::clazz[]
