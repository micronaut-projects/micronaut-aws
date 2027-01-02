import io.micronaut.internal.aws.tasks.CompleteConfigurationPropertiesAction

plugins {
    id("io.micronaut.build.internal.aws-module")
}

dependencies {
    api(platform(libs.boms.aws.java.sdk.v2))
    api(projects.micronautAwsCommon)
    compileOnly(libs.graal.sdk)
    implementation(projects.micronautAwsUa)

    // Clients
    compileOnly(libs.awssdk.url.connection.client)
    compileOnly(libs.awssdk.netty.nio.client)
    compileOnly(libs.awssdk.apache.client)
    compileOnly(libs.awssdk.apache5.client)
    compileOnly(libs.awssdk.aws.crt.client)

    // Services
    compileOnly(libs.awssdk.apigatewaymanagementapi)
    compileOnly(libs.awssdk.s3)
    compileOnly(libs.awssdk.dynamodb)
    compileOnly(libs.awssdk.ses)
    compileOnly(libs.awssdk.sns)
    compileOnly(libs.awssdk.sqs)
    compileOnly(libs.awssdk.ssm)
    compileOnly(libs.awssdk.secretsmanager)
    compileOnly(libs.awssdk.servicediscovery)
    compileOnly(libs.awssdk.cloudwatchlogs)
    compileOnly(libs.awssdk.lambda)

    // Tests
    testAnnotationProcessor(mn.micronaut.inject.java)
    testImplementation(libs.awssdk.cloudwatchlogs)
    testImplementation(libs.awssdk.apigatewaymanagementapi)
    testImplementation(libs.awssdk.servicediscovery)
    testImplementation(libs.awssdk.s3)
    testImplementation(libs.awssdk.dynamodb)
    testImplementation(libs.awssdk.ses)
    testImplementation(libs.awssdk.secretsmanager)
    testImplementation(libs.awssdk.sns)
    testImplementation(libs.awssdk.sqs)
    testImplementation(libs.awssdk.ssm)
    testImplementation(libs.awssdk.rekognition)
    testImplementation(libs.awssdk.lambda)
    testRuntimeOnly(libs.jcl.over.slf4j)

    testRuntimeOnly(mn.snakeyaml)
    testRuntimeOnly(mn.micronaut.jackson.databind)
}

// The Apache HttpClient 4.x and 5.x builders share a prefix, and so do the two CRT builders
tasks.named("compileJava") {
    doLast(CompleteConfigurationPropertiesAction())
}
