plugins {
    base
    alias(libs.plugins.kover)
}

// Coverage of all the modules together: each module's tests also count for the code of the modules it uses.
dependencies {
    kover(project(":domain"))
    kover(project(":application"))
    kover(project(":adapters:sqlparser"))
    kover(project(":adapters:jdbc"))
    kover(project(":adapters:secrets"))
    kover(project(":adapters:audit"))
    kover(project(":adapters:mcp"))
    kover(project(":app"))
}

kover {
    reports {
        verify {
            // The dialects of PostgreSQL, MySQL/MariaDB and SQL Server are exercised by the container jobs in CI, not by
            // this report, which only sees the engines that run without Docker (H2 and SQLite).
            rule("Line coverage of the whole project") {
                minBound(90)
            }
        }
    }
}

tasks.check {
    dependsOn(tasks.koverVerify)
}
