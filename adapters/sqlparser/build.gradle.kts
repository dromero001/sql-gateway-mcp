plugins {
    id("sqlgateway.kotlin-conventions")
}

// The SqlClassifier port over JSqlParser.
dependencies {
    implementation(project(":application"))
    implementation(libs.jsqlparser)
}
