import { Ssml } from "java:io.micronaut.aws.alexa.ssml";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest({ startApplication: false })
export class AudioSpec {

    @Test
    speaksTheExample(): void {
        Assertions.assertEquals("<speak>Welcome to Ride Hailer. <audio src=\"soundbank://soundlibrary/transportation/amzn_sfx_car_accelerate_01\"/></speak>",
        //tag::ssmlsample[]
        new Ssml().speak(new Ssml("Welcome to Ride Hailer. ").audio("soundbank://soundlibrary/transportation/amzn_sfx_car_accelerate_01").build()).build()
        //end::ssmlsample[]
        );
    }
}
