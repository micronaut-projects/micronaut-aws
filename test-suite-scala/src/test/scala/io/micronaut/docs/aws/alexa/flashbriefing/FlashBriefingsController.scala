package io.micronaut.docs.aws.alexa.flashbriefing

//tag::clazz[]
import io.micronaut.aws.alexa.flashbriefing.FlashBriefingItem
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import jakarta.validation.Validator

import scala.jdk.CollectionConverters.*

@Controller("/news")
class FlashBriefingsController(validator: Validator, flashBriefingRepository: FlashBriefingRepository):

  @Get // <1>
  def index(): java.util.List[FlashBriefingItem] =
    flashBriefingRepository.find()
      .filter(item => validator.validate(item).isEmpty) // <2>
      .sorted // <3>
      .take(5) // <4>
      .asJava
//end::clazz[]
