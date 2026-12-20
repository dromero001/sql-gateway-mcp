package io.github.dromero001.sqlgateway.adapters.secrets

import io.github.dromero001.sqlgateway.application.port.SecretResolver
import io.github.dromero001.sqlgateway.domain.GatewayError
import io.github.dromero001.sqlgateway.domain.Outcome
import io.github.dromero001.sqlgateway.domain.SecretReference

/**
 * Resolves `env:` references from the environment of the server process (ADR 5). `keychain:` references are
 * recognised but not resolved in v1: reading the keychain of each operating system could not be tested on all three
 * in CI, so it stays on the roadmap and the error says so.
 */
class EnvSecretResolver(
    private val environment: (String) -> String? = System::getenv,
) : SecretResolver {
    override fun resolve(reference: SecretReference): Outcome<String> =
        when (reference) {
            is SecretReference.Env -> {
                environment(reference.variable)?.takeIf { it.isNotEmpty() }?.let { Outcome.Success(it) }
                    ?: failure(
                        "the environment variable of $reference is not set, or empty, in the server's environment",
                    )
            }

            is SecretReference.Keychain -> {
                failure(
                    "$reference: keychain references are not supported yet; set the password in an environment " +
                        "variable and refer to it as env:VARIABLE",
                )
            }
        }

    private fun failure(reason: String) = Outcome.Failure(GatewayError.InvalidRequest(reason))
}
