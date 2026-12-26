package io.micronaut.docs.function.aws

import io.micronaut.context.ApplicationContext
import io.micronaut.docs.function.client.aws.atnamed
import io.micronaut.docs.function.client.aws.methodnamed
import io.micronaut.function.client.FunctionDefinition
import io.micronaut.function.client.aws.v2.AwsInvokeRequestDefinition
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

import scala.compiletime.uninitialized
import scala.jdk.CollectionConverters.*

@MicronautTest(startApplication = false)
class AnalyticsClientTest:

  @Inject
  var applicationContext: ApplicationContext = uninitialized

  @Test
  def testSetupFunctionDefinitions(): Unit =
    val definitions = applicationContext.getBeansOfType(classOf[FunctionDefinition]).asScala

    assertEquals(1, definitions.size)
    val definition = assertInstanceOf(classOf[AwsInvokeRequestDefinition], definitions.head)
    assertEquals("analytics", definition.getName)

  @Test
  def functionClientsAreBeans(): Unit =
    assertTrue(applicationContext.containsBean(classOf[methodnamed.AnalyticsClient]))
    assertTrue(applicationContext.containsBean(classOf[atnamed.AnalyticsClient]))
