import { HandlerInput } from "java:com.amazon.ask.dispatcher.request.handler";
import { Intent, IntentRequest, LaunchRequest, Request, RequestEnvelope } from "java:com.amazon.ask.model";
import { SimpleCard, SsmlOutputSpeech } from "java:com.amazon.ask.model.ui";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { HelloWorldIntentHandler } from "./HelloWorldIntentHandler";

@MicronautTest({ startApplication: false })
export class HelloWorldIntentHandlerTest {
    @Inject private readonly handler!: HelloWorldIntentHandler;

    @Test
    handlesTheHelloWorldIntent(): void {
        const input = handlerInput(IntentRequest.builder()
            .withIntent(Intent.builder().withName("HelloWorldIntent").build())
            .build());

        Assertions.assertTrue(this.handler.canHandle(input));
        Assertions.assertFalse(this.handler.canHandle(handlerInput(LaunchRequest.builder().build())));

        const response = this.handler.handle(input).get();

        const speech = response.getOutputSpeech();
        Assertions.assertTrue(speech instanceof SsmlOutputSpeech);
        Assertions.assertEquals("<speak>Hello world</speak>", (speech as SsmlOutputSpeech).getSsml());
        const card = response.getCard();
        Assertions.assertTrue(card instanceof SimpleCard);
        Assertions.assertEquals("HelloWorld", (card as SimpleCard).getTitle());
        Assertions.assertEquals("Hello world", (card as SimpleCard).getContent());
    }
}

function handlerInput(request: Request): HandlerInput {
    return HandlerInput.builder()
        .withRequestEnvelope(RequestEnvelope.builder().withRequest(request).build())
        .build();
}
