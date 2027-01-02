package io.micronaut.docs.aws.alexa.flashbriefing

import io.micronaut.core.`type`.Argument
import io.micronaut.http.HttpRequest
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

import scala.compiletime.uninitialized
import scala.jdk.CollectionConverters.*

@MicronautTest
class FlashBriefingsControllerTest:

  @Inject
  @Client("/")
  var httpClient: HttpClient = uninitialized

  @Test
  def fetchNews(): Unit =
    val news = httpClient.toBlocking
      .retrieve(HttpRequest.GET[Any]("/news"), Argument.listOf(Argument.mapOf(classOf[String], classOf[Object])))

    assertEquals(
      List("EXAMPLE_CHANNEL_MULTI_ITEM_JSON_TTS_1", "EXAMPLE_CHANNEL_MULTI_ITEM_JSON_TTS_2"),
      news.asScala.map(_.get("uid")).toList
    )
