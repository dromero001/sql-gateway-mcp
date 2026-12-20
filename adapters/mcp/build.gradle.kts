plugins {
    id("sqlgateway.kotlin-conventions")
}

// The driving adapter: the MCP server (official Kotlin SDK), its tool schemas and the result formatting.
dependencies {
    implementation(project(":application"))
    implementation(libs.mcp.kotlin.sdk.server)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(testFixtures(project(":application")))
    testRuntimeOnly(libs.slf4j.simple)
}
