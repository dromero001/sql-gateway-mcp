import java.util.zip.ZipFile

plugins {
    id("sqlgateway.kotlin-conventions")
    application
}

// Configuration loading, wiring and main. The only module that knows every other one.
dependencies {
    implementation(project(":application"))
    implementation(project(":adapters:sqlparser"))
    implementation(project(":adapters:jdbc"))
    implementation(project(":adapters:secrets"))
    implementation(project(":adapters:audit"))
    implementation(project(":adapters:mcp"))
    implementation(libs.tomlj)
    compileOnly(libs.checker.qual)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    runtimeOnly(libs.slf4j.simple)
}

val mainClassName = "io.github.dromero001.sqlgateway.app.MainKt"
val appName = "sql-gateway-mcp"

application {
    mainClass = mainClassName
    applicationName = appName
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED")
}

tasks.processResources {
    val version = project.version.toString()
    inputs.property("version", version)
    filesMatching("sql-gateway.properties") { expand("version" to version) }
}

// The demo bank database (DESIGN, Evaluation): ./gradlew :app:demoDatabase writes build/demo/bank-demo.db.
val demoDatabase by tasks.registering(JavaExec::class) {
    description = "Generates the demo bank database (SQLite, invented data) into build/demo/bank-demo.db."
    group = "application"
    val target = layout.buildDirectory.file("demo/bank-demo.db")
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = mainClassName
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    argumentProviders += CommandLineArgumentProvider { listOf("--create-demo", target.get().asFile.absolutePath) }
    outputs.file(target)
}

// Packaging (release.yml): a runnable JAR with every dependency, and a jpackage'd app image with its own Java runtime.

/** The JDBC drivers register through META-INF/services: their service files are merged, not overwritten. */
val mergedServices by tasks.registering {
    val runtime: FileCollection = configurations.runtimeClasspath.get()
    val output = layout.buildDirectory.dir("merged-services/META-INF/services")
    inputs.files(runtime)
    outputs.dir(output)
    doLast {
        val services = sortedMapOf<String, MutableSet<String>>()
        runtime.filter { it.name.endsWith(".jar") }.forEach { jar ->
            ZipFile(jar).use { zip ->
                zip
                    .entries()
                    .asSequence()
                    .filter { !it.isDirectory && it.name.startsWith("META-INF/services/") }
                    .forEach { entry ->
                        services.getOrPut(entry.name.removePrefix("META-INF/services/")) { linkedSetOf() } +=
                            zip
                                .getInputStream(entry)
                                .bufferedReader()
                                .readLines()
                                .map { it.substringBefore('#').trim() }
                                .filter { it.isNotEmpty() }
                    }
            }
        }
        val folder = output.get().asFile
        folder.deleteRecursively()
        folder.mkdirs()
        services.forEach { (name, implementations) ->
            folder.resolve(name).writeText(implementations.joinToString("\n", postfix = "\n"))
        }
    }
}

val fatJar by tasks.registering(Jar::class) {
    description = "Builds the runnable JAR with every dependency: java -jar sql-gateway-mcp-<version>-all.jar"
    group = "distribution"
    archiveBaseName = appName
    archiveClassifier = "all"
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    manifest {
        attributes(
            "Main-Class" to mainClassName,
            "Implementation-Title" to appName,
            "Implementation-Version" to project.version,
            "Multi-Release" to "true",
            "Enable-Native-Access" to "ALL-UNNAMED",
        )
    }
    // The merged service files come first, so that the copies inside the dependencies are the duplicates left out.
    from(mergedServices.map { layout.buildDirectory.dir("merged-services") })
    from(sourceSets.main.get().output)
    val runtime = configurations.runtimeClasspath
    from(runtime.map { files -> files.map { if (it.isDirectory) it else zipTree(it) } }) {
        exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/*.EC", "META-INF/INDEX.LIST")
        exclude("module-info.class", "META-INF/versions/*/module-info.class")
    }
}

val jpackageInput by tasks.registering(Sync::class) {
    from(fatJar)
    into(layout.buildDirectory.dir("jpackage/input"))
}

val operatingSystem: String =
    System.getProperty("os.name").lowercase().let {
        when {
            it.startsWith("windows") -> "windows"
            it.startsWith("mac") -> "macos"
            else -> "linux"
        }
    }

val jpackageImage by tasks.registering(Exec::class) {
    description = "Packages the server with its own Java runtime for this operating system (jpackage app image)."
    group = "distribution"
    dependsOn(jpackageInput)
    val jdk =
        javaToolchains
            .launcherFor {
                languageVersion = JavaLanguageVersion.of(25)
            }.map { it.metadata.installationPath }
    val input = layout.buildDirectory.dir("jpackage/input")
    val image = layout.buildDirectory.dir("jpackage/image")
    val jarName = fatJar.flatMap { it.archiveFileName }
    val version = project.version.toString()
    val windows = operatingSystem == "windows"
    val name = appName
    val main = mainClassName
    inputs.dir(input)
    outputs.dir(image)
    doFirst {
        image.get().asFile.deleteRecursively()
        executable =
            jdk
                .get()
                .file("bin/jpackage" + if (windows) ".exe" else "")
                .asFile.absolutePath
        args(
            listOf(
                "--type",
                "app-image",
                "--name",
                name,
                "--app-version",
                version,
                "--vendor",
                "David Romero",
                "--description",
                "MCP server for read-only access to SQL databases",
                "--input",
                input.get().asFile.absolutePath,
                "--main-jar",
                jarName.get(),
                "--main-class",
                main,
                "--java-options",
                "--enable-native-access=ALL-UNNAMED",
                "--java-options",
                "-Dkotlin-logging.logStartupMessage=false",
                "--dest",
                image.get().asFile.absolutePath,
            ) + if (windows) listOf("--win-console") else emptyList(),
        )
    }
}

val jpackageZip by tasks.registering(Zip::class) {
    description = "Zips the app image for this operating system, for the GitHub release."
    group = "distribution"
    from(jpackageImage)
    // Gradle gives every archived file the same permissions; the launcher and the runtime need theirs to run.
    useFileSystemPermissions()
    archiveFileName = "$appName-${project.version}-$operatingSystem.zip"
    destinationDirectory = layout.buildDirectory.dir("distributions")
}

// The entry point only reads the process's arguments and exits; the CLI it calls is tested.
kover {
    reports {
        filters {
            excludes {
                classes("io.github.dromero001.sqlgateway.app.MainKt")
            }
        }
    }
}
