package io.github.dromero001.sqlgateway.domain

/** Where a connection's password lives (ADR 5): the configuration holds this reference, never the value. */
sealed interface SecretReference {
    data class Env(
        val variable: String,
    ) : SecretReference {
        override fun toString() = "env:$variable"
    }

    data class Keychain(
        val entry: String,
    ) : SecretReference {
        override fun toString() = "keychain:$entry"
    }

    companion object {
        private val name = Regex("[A-Za-z0-9_.-]{1,128}")

        fun parse(text: String): Outcome<SecretReference> {
            val target = text.substringAfter(':', missingDelimiterValue = "")
            val reference =
                when {
                    !name.matches(target) -> null
                    text.startsWith("env:") -> Env(target)
                    text.startsWith("keychain:") -> Keychain(target)
                    else -> null
                }
            return reference?.let { Outcome.Success(it) } ?: Outcome.Failure(
                GatewayError.InvalidRequest(
                    "a password is given as a reference, env:VARIABLE or keychain:entry, never as the value itself",
                ),
            )
        }
    }
}
