plugins {
    id("io.micronaut.build.internal.aws-module")
}
dependencies {
    api(mn.micronaut.http.server)
    api(mn.micronaut.http.client.core)
    api(projects.micronautFunctionAws)
    api(libs.managed.aws.lambda.events)
    api(mnServlet.micronaut.servlet.core)
    implementation(mnReactor.micronaut.reactor)
    compileOnly(mnSecurity.micronaut.security)
    testImplementation(mn.micronaut.jackson.databind)
    testImplementation(mnSecurity.micronaut.security)
    testImplementation(mnViews.micronaut.views.handlebars)
    testImplementation(mnTest.micronaut.test.junit5)
    testRuntimeOnly(mnTest.junit.jupiter.engine)
    testAnnotationProcessor(mn.micronaut.inject.java)
}

spotless {
    java {
        targetExclude("**/io/micronaut/function/aws/proxy/QueryStringDecoder.java")
    }
}

