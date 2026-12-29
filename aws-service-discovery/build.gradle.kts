plugins {
    id("io.micronaut.build.internal.aws-module")
}

dependencies {
    api(mnDiscoveryClient.micronaut.discovery.client)
    api(projects.micronautAwsSdkV2)
    // in the signatures of the superclass of the registration client
    compileOnly(mn.reactor)
    implementation(libs.awssdk.servicediscovery)
    implementation(mn.micronaut.jackson.databind)
    testImplementation(mn.reactor)
    testImplementation(mn.micronaut.http.server.netty)
}
