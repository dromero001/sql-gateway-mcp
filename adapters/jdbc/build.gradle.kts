plugins {
    id("sqlgateway.kotlin-conventions")
}

// DatabaseCatalog and QueryExecutor over JDBC, with one Dialect per engine and a generic fallback.
dependencies {
    implementation(project(":application"))
    // The drivers of the engines tested in CI are bundled; any other JDBC driver can be dropped into drivers/.
    runtimeOnly(libs.h2)
    runtimeOnly(libs.sqlite.jdbc)
    implementation(libs.postgresql)
    runtimeOnly(libs.mysql.connector.j)
    runtimeOnly(libs.mariadb.java.client)
    runtimeOnly(libs.mssql.jdbc)

    // The contract tests run the whole stack (classifier, use cases, masking) against each engine.
    testImplementation(testFixtures(project(":application")))
    testImplementation(project(":adapters:sqlparser"))
    testImplementation(platform(libs.testcontainers.bom))
    testImplementation(libs.testcontainers.postgresql)
    testImplementation(libs.testcontainers.mysql)
    testImplementation(libs.testcontainers.mariadb)
    testImplementation(libs.testcontainers.mssqlserver)
    testRuntimeOnly(libs.slf4j.simple)
}

// Tests tagged "containers" need Docker (Testcontainers). They never run with `check` on a machine without Docker;
// the CI runs them per engine: ./gradlew :adapters:jdbc:containerTest -Psqlgateway.engines=postgresql
tasks.test {
    useJUnitPlatform { excludeTags("containers") }
}

val containerTest by tasks.registering(Test::class) {
    description = "Runs the contract and defence tests against real engines in containers (needs Docker)."
    group = "verification"
    testClassesDirs =
        sourceSets.test
            .get()
            .output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags("containers") }
    systemProperty("sqlgateway.engines", providers.gradleProperty("sqlgateway.engines").getOrElse(""))
    outputs.upToDateWhen { false }
}
