//tag::clazz[]
import { HandlerInput, RequestHandler } from "java:com.amazon.ask.dispatcher.request.handler";
import { Response } from "java:com.amazon.ask.model";
import { Predicates } from "java:com.amazon.ask.request";
import { Singleton } from "java:jakarta.inject";
import type { JavaOptional } from "micronaut";

@Singleton // <1>
export class HelloWorldIntentHandler implements RequestHandler {

    canHandle(input: HandlerInput): boolean {
        return input.matches(Predicates.intentName("HelloWorldIntent"));
    }

    handle(input: HandlerInput): JavaOptional<Response> {
        const speechText = "Hello world";
        return input.getResponseBuilder()
            .withSpeech(speechText)
            .withSimpleCard("HelloWorld", speechText)
            .build();
    }
}
//end::clazz[]
