package io.micronaut.docs.aws.alexa.handlers

//tag::clazz[]
import com.amazon.ask.dispatcher.request.handler.HandlerInput
import com.amazon.ask.dispatcher.request.handler.RequestHandler
import com.amazon.ask.model.Response
import com.amazon.ask.request.Predicates
import jakarta.inject.Singleton

import java.util.Optional

@Singleton // <1>
class HelloWorldIntentHandler extends RequestHandler:

  override def canHandle(input: HandlerInput): Boolean =
    input.matches(Predicates.intentName("HelloWorldIntent"))

  override def handle(input: HandlerInput): Optional[Response] =
    val speechText = "Hello world"
    input.getResponseBuilder
      .withSpeech(speechText)
      .withSimpleCard("HelloWorld", speechText)
      .build()
//end::clazz[]
