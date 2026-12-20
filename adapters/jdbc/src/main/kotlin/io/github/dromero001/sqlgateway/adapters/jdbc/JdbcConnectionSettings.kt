package io.github.dromero001.sqlgateway.adapters.jdbc

import io.github.dromero001.sqlgateway.domain.ConnectionName
import io.github.dromero001.sqlgateway.domain.SecretReference
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Driver
import java.sql.DriverManager
import java.util.ServiceLoader
import kotlin.io.path.extension
import kotlin.io.path.listDirectoryEntries

/**
 * How to reach one configured database. The password is a reference (ADR 5), resolved only when a connection opens;
 * [properties] are extra driver properties from the configuration, which can never override the read-only ones the
 * dialect sets.
 */
data class JdbcConnectionSettings(
    val name: ConnectionName,
    val url: String,
    val user: String?,
    val password: SecretReference?,
    val properties: Map<String, String> = emptyMap(),
)

/**
 * Finds the JDBC driver for a URL among the bundled drivers and the JARs of a `drivers/` folder, so that any engine
 * with a JDBC driver works (DESIGN, v1 scope) without the server knowing about it.
 */
class DriverLocator(
    extraJars: List<Path> = emptyList(),
) {
    private val loader: ClassLoader =
        if (extraJars.isEmpty()) {
            DriverLocator::class.java.classLoader
        } else {
            URLClassLoader(extraJars.map { it.toUri().toURL() }.toTypedArray(), DriverLocator::class.java.classLoader)
        }

    private val drivers: List<Driver> by lazy {
        (ServiceLoader.load(Driver::class.java, loader).toList() + DriverManager.drivers().toList())
            .distinctBy { it.javaClass.name }
    }

    fun driverFor(url: String): Driver? = drivers.firstOrNull { runCatching { it.acceptsURL(url) }.getOrDefault(false) }

    companion object {
        /** The bundled drivers plus every `.jar` in [folder], if it exists. */
        fun withFolder(folder: Path): DriverLocator =
            DriverLocator(
                if (Files.isDirectory(
                        folder,
                    )
                ) {
                    folder.listDirectoryEntries().filter { it.extension == "jar" }.sorted()
                } else {
                    emptyList()
                },
            )
    }
}
