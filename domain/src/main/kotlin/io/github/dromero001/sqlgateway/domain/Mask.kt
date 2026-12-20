package io.github.dromero001.sqlgateway.domain

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** How a masked value is shown (ADR 4). */
sealed interface Mask {
    /** Replaced entirely. */
    data object Redact : Mask

    /** A keyed hash: equal values stay equal, so the model can still group and join on them. */
    data object Hash : Mask

    /** Only the last [count] characters are shown. */
    data class KeepLast(
        val count: Int,
    ) : Mask

    companion object {
        private val keepLast = Regex("keep-last-([0-9]{1,2})")

        fun parse(text: String): Outcome<Mask> {
            val count =
                keepLast
                    .matchEntire(text)
                    ?.groupValues
                    ?.get(1)
                    ?.toInt()
            return when {
                text == "redact" -> {
                    Outcome.Success(Redact)
                }

                text == "hash" -> {
                    Outcome.Success(Hash)
                }

                count != null && count > 0 -> {
                    Outcome.Success(KeepLast(count))
                }

                else -> {
                    Outcome.Failure(
                        GatewayError.InvalidRequest("a mask is redact, hash or keep-last-N (N > 0); '$text' is not"),
                    )
                }
            }
        }

        /** The mask that reveals least: redact, then hash, then the keep-last that keeps fewest characters. */
        fun strongest(masks: Collection<Mask>): Mask? =
            masks.minByOrNull { mask ->
                when (mask) {
                    Redact -> 0
                    Hash -> 1
                    is KeepLast -> 1 + mask.count
                }
            }
    }
}

/** Applies masks. The hash key is random per server run, so a hash cannot be reversed with a dictionary. */
class Masker(
    key: ByteArray,
) {
    private val keySpec = SecretKeySpec(key.copyOf(), ALGORITHM)

    fun apply(
        mask: Mask,
        value: String,
    ): String =
        when (mask) {
            Mask.Redact -> "[masked]"
            Mask.Hash -> "hash:" + hmac(value).take(HASH_CHARS)
            is Mask.KeepLast -> HIDDEN + if (value.length > mask.count) value.takeLast(mask.count) else ""
        }

    private fun hmac(value: String): String {
        val mac = Mac.getInstance(ALGORITHM)
        mac.init(keySpec)
        return mac.doFinal(value.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val ALGORITHM = "HmacSHA256"
        const val HASH_CHARS = 16
        const val HIDDEN = "****"
    }
}
