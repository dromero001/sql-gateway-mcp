package io.github.dromero001.sqlgateway.architecture

import com.lemonappdev.konsist.api.Konsist
import com.lemonappdev.konsist.api.verify.assertTrue
import org.junit.jupiter.api.Test

/**
 * The dependency rules of the hexagonal architecture (DESIGN, Architecture). The Gradle modules already stop a module
 * from using one it does not declare; these tests state the rules themselves, including the ones a module declaration
 * cannot express, such as which JDK packages the domain may use.
 */
class LayersTest {
    private val root = "io.github.dromero001.sqlgateway"
    private val adapters = listOf("sqlparser", "jdbc", "secrets", "audit", "mcp")

    @Test
    fun `the domain uses nothing but the Kotlin standard library and a few pure JDK packages`() {
        val allowed = listOf("$root.domain.", "kotlin.", "java.math.", "java.time.", "java.security.", "javax.crypto.")

        Konsist.scopeFromProduction("domain").files.assertTrue { file ->
            file.imports.all { import -> allowed.any { import.name.startsWith(it) } }
        }
    }

    @Test
    fun `the application uses only the domain and the standard library, never JDBC or a framework`() {
        val allowed = listOf("$root.domain.", "$root.application.", "kotlin.", "java.time.")

        Konsist.scopeFromProduction("application").files.assertTrue { file ->
            file.imports.all { import -> allowed.any { import.name.startsWith(it) } }
        }
    }

    @Test
    fun `the adapters do not know each other nor the app`() {
        adapters.forEach { adapter ->
            val others = adapters.filter { it != adapter }.map { "$root.adapters.$it." } + "$root.app."
            Konsist.scopeFromProduction("adapters/$adapter").files.assertTrue { file ->
                file.imports.none { import -> others.any { import.name.startsWith(it) } }
            }
        }
    }

    @Test
    fun `every production file lives in the package of its module`() {
        val modules =
            mapOf("domain" to "domain", "application" to "application", "app" to "app") +
                adapters.associate { "adapters/$it" to "adapters.$it" }
        modules.forEach { (module, packagePrefix) ->
            Konsist.scopeFromProduction(module).files.assertTrue { file ->
                file.packagee?.name?.startsWith("$root.$packagePrefix") == true
            }
        }
    }

    @Test
    fun `only the composition root of the app wires the adapters`() {
        Konsist
            .scopeFromProduction()
            .files
            .filter { file -> file.imports.any { it.name.startsWith("$root.adapters.") } }
            .filterNot { it.packagee?.name?.startsWith("$root.adapters.") == true }
            .assertTrue { it.packagee?.name == "$root.app.wiring" }
    }

    @Test
    fun `the domain and the use cases never touch JDBC, the MCP SDK or the SQL parser`() {
        val forbidden = listOf("java.sql.", "javax.sql.", "io.modelcontextprotocol.", "net.sf.jsqlparser.")
        (Konsist.scopeFromProduction("domain").files + Konsist.scopeFromProduction("application").files)
            .assertTrue { file -> file.imports.none { import -> forbidden.any { import.name.startsWith(it) } } }
    }
}
