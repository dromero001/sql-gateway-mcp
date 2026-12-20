package io.github.dromero001.sqlgateway.domain

import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test

class MaskTest {
    private val masker = Masker(key = ByteArray(32) { it.toByte() })

    @Test
    fun `masks are written in the configuration as redact, hash or keep-last-N`() {
        Mask.parse("redact") shouldBe Outcome.Success(Mask.Redact)
        Mask.parse("hash") shouldBe Outcome.Success(Mask.Hash)
        Mask.parse("keep-last-4") shouldBe Outcome.Success(Mask.KeepLast(4))
        Mask.parse("show-all").shouldBeInstanceOf<Outcome.Failure>()
        Mask.parse("keep-last-0").shouldBeInstanceOf<Outcome.Failure>()
    }

    @Test
    fun `redact replaces the whole value`() {
        masker.apply(Mask.Redact, "ES9121000418450200051332") shouldBe "[masked]"
    }

    @Test
    fun `keep-last shows only the last characters, behind a fixed prefix that hides the length`() {
        masker.apply(Mask.KeepLast(4), "ES9121000418450200051332") shouldBe "****1332"
        masker.apply(Mask.KeepLast(4), "ES91") shouldBe "****"
    }

    @Test
    fun `hash is keyed, so equal values can be compared but not looked up in a dictionary`() {
        val first = masker.apply(Mask.Hash, "ana@example.com")
        first shouldStartWith "hash:"
        first.length shouldBe "hash:".length + 16
        masker.apply(Mask.Hash, "ana@example.com") shouldBe first
        masker.apply(Mask.Hash, "luis@example.com") shouldNotBe first
        Masker(key = ByteArray(32)).apply(Mask.Hash, "ana@example.com") shouldNotBe first
    }

    @Test
    fun `the strongest of several masks is redact, then hash, then keep-last`() {
        Mask.strongest(listOf(Mask.KeepLast(4), Mask.Hash)) shouldBe Mask.Hash
        Mask.strongest(listOf(Mask.Hash, Mask.Redact)) shouldBe Mask.Redact
        Mask.strongest(listOf(Mask.KeepLast(2), Mask.KeepLast(4))) shouldBe Mask.KeepLast(2)
        Mask.strongest(emptyList()) shouldBe null
    }
}
