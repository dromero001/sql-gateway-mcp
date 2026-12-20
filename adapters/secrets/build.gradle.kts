plugins {
    id("sqlgateway.kotlin-conventions")
}

// The SecretResolver port: secrets by reference (ADR 5).
dependencies {
    implementation(project(":application"))
}
