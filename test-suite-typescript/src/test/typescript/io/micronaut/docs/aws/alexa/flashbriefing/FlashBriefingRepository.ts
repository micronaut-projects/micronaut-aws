import { FlashBriefingItem } from "java:io.micronaut.aws.alexa.flashbriefing";
import { Singleton } from "java:jakarta.inject";
import { LocalDateTime, ZoneId, ZonedDateTime } from "java:java.time";

@Singleton
export class FlashBriefingRepository {

    find(): FlashBriefingItem[] {
        const one = new FlashBriefingItem();
        one.setUid("EXAMPLE_CHANNEL_MULTI_ITEM_JSON_TTS_1");
        one.setUpdateDate(ZonedDateTime.of(LocalDateTime.of(2016, 4, 10, 0, 0), ZoneId.of("Europe/Paris")));
        one.setTitleText("Multi Item JSON (TTS)");
        one.setMainText("This channel has multiple TTS JSON items. This is the first item.");
        one.setRedirectionUrl("https://www.amazon.com");

        const two = new FlashBriefingItem();
        two.setUid("EXAMPLE_CHANNEL_MULTI_ITEM_JSON_TTS_2");
        two.setUpdateDate(ZonedDateTime.of(LocalDateTime.of(2016, 4, 11, 0, 0), ZoneId.of("Europe/Paris")));
        two.setTitleText("Multi Item JSON (TTS)");
        two.setMainText("This channel has multiple TTS JSON items. This is the second item.");
        two.setRedirectionUrl("https://www.amazon.com");

        // not valid: it has no text
        const three = new FlashBriefingItem();
        three.setUid("EXAMPLE_CHANNEL_MULTI_ITEM_JSON_TTS_3");
        three.setUpdateDate(ZonedDateTime.of(LocalDateTime.of(2016, 4, 12, 0, 0), ZoneId.of("Europe/Paris")));

        return [one, two, three];
    }
}
