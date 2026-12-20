plugins {
    id("sqlgateway.kotlin-conventions")
    `java-test-fixtures`
}

// Use cases and the ports they drive. Depends only on the domain, whose types the ports expose.
// Its test fixtures (fakes of the ports) are shared with the driving adapter's tests.
dependencies {
    api(project(":domain"))
}
