plugins {
    id("sqlgateway.kotlin-conventions")
}

// The architecture rules as tests. Konsist reads the Kotlin sources of every module, so this module depends on none:
// it checks their imports as written.
dependencies {
    testImplementation(libs.konsist)
}

tasks.test {
    // The tests read the other modules' sources, so they must run again whenever any of them changes.
    inputs
        .files(
            fileTree(rootDir) {
                include("*/src/**/*.kt", "adapters/*/src/**/*.kt")
            },
        ).withPropertyName("sources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
