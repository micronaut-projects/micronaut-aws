//tag::clazz[]
import { FlashBriefingItem } from "java:io.micronaut.aws.alexa.flashbriefing";
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { Validator } from "java:jakarta.validation";
import { FlashBriefingRepository } from "./FlashBriefingRepository";

@Controller("/news")
export class FlashBriefingsController {

    constructor(private readonly validator: Validator,
                private readonly flashBriefingRepository: FlashBriefingRepository) {
    }

    @Get() // <1>
    index(): FlashBriefingItem[] {
        return this.flashBriefingRepository.find()
            .filter(item => this.validator.validate(item).isEmpty()) // <2>
            .sort((a, b) => a.compareTo(b)) // <3>
            .slice(0, 5); // <4>
    }
}
//end::clazz[]
