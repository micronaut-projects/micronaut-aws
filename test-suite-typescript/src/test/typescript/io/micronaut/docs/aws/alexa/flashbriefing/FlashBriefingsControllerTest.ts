import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
export class FlashBriefingsControllerTest {
    @Inject @Client("/") private readonly httpClient!: HttpClient;

    @Test
    async servesTheValidItemsNewestFirst(): Promise<void> {
        const news = JSON.parse((await this.httpClient.retrieve("/news"))!) as { uid: string }[];

        Assertions.assertEquals("EXAMPLE_CHANNEL_MULTI_ITEM_JSON_TTS_2,EXAMPLE_CHANNEL_MULTI_ITEM_JSON_TTS_1",
            news.map(item => item.uid).join());
    }
}
