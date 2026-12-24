plugins {
    id("io.micronaut.build.internal.aws-tests-scala")
}

dependencies {
    testImplementation(projects.micronautFunctionAws)
    testImplementation(projects.micronautFunctionClientAws)
}
