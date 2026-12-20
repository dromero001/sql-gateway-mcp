pluginManagement {
    includeBuild("build-logic")
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        mavenCentral()
    }
}

rootProject.name = "sql-gateway-mcp"

include(
    ":domain",
    ":application",
    ":adapters:sqlparser",
    ":adapters:jdbc",
    ":adapters:secrets",
    ":adapters:audit",
    ":adapters:mcp",
    ":app",
    ":architecture-tests",
)
