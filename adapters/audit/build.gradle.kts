plugins {
    id("sqlgateway.kotlin-conventions")
}

// The AuditLog port as an append-only JSON Lines file.
dependencies {
    implementation(project(":application"))
    implementation(libs.kotlinx.serialization.json)
}
