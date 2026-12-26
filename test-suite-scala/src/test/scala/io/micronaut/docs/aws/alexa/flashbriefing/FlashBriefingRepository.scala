package io.micronaut.docs.aws.alexa.flashbriefing

import io.micronaut.aws.alexa.flashbriefing.FlashBriefingItem
import jakarta.inject.Singleton

import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

@Singleton
class FlashBriefingRepository:

  def find(): List[FlashBriefingItem] = List(
    item(1, "This channel has multiple TTS JSON items. This is the first item."),
    item(2, "This channel has multiple TTS JSON items. This is the second item.")
  )

  private def item(number: Int, text: String): FlashBriefingItem =
    val item = FlashBriefingItem()
    item.setUid(s"EXAMPLE_CHANNEL_MULTI_ITEM_JSON_TTS_$number")
    item.setUpdateDate(ZonedDateTime.of(LocalDateTime.of(2016, 4, 10, 0, 0), ZoneId.of("Europe/Paris")))
    item.setTitleText("Multi Item JSON (TTS)")
    item.setMainText(text)
    item.setRedirectionUrl("https://www.amazon.com")
    item
