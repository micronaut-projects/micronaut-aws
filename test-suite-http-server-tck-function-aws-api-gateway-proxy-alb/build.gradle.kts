plugins {
    id("io.micronaut.build.internal.aws.http-server-tck-module")
}

dependencies {
    // the PostDiscoveryFilter that excludes single TCK tests
    testImplementation("org.junit.platform:junit-platform-launcher")
    testImplementation(projects.micronautFunctionAwsApiProxy)
    testImplementation(projects.micronautFunctionAwsApiProxyTest)
    testImplementation(mnReactor.micronaut.reactor)
    testImplementation(mn.micronaut.jackson.databind)
}
