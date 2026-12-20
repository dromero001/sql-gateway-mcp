package io.github.dromero001.sqlgateway.domain

/** The result of an operation that can fail with a [GatewayError]: a refused call is a result, not a crash. */
sealed interface Outcome<out T> {
    data class Success<out T>(
        val value: T,
    ) : Outcome<T>

    data class Failure(
        val error: GatewayError,
    ) : Outcome<Nothing>
}

/** Applies [transform] to a success and passes a failure through unchanged. */
inline fun <T, R> Outcome<T>.map(transform: (T) -> R): Outcome<R> =
    when (this) {
        is Outcome.Success -> Outcome.Success(transform(value))
        is Outcome.Failure -> this
    }

/** Chains an operation that can itself fail. */
inline fun <T, R> Outcome<T>.flatMap(transform: (T) -> Outcome<R>): Outcome<R> =
    when (this) {
        is Outcome.Success -> transform(value)
        is Outcome.Failure -> this
    }
