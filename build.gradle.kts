plugins {
    id("io.micronaut.build.internal.parent")
    id("io.micronaut.build.internal.dependency-updates")
}

configurations.all {
    resolutionStrategy {
        preferProjectModules()
    }
}
