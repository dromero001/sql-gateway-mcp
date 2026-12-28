package io.github.dromero001.sqlgateway.domain

import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test

class LimitsTest {
    @Test
    fun `the defaults keep a result small enough for a model's context`() {
        Limits.DEFAULTS shouldBe
            Limits(timeoutSeconds = 30, maxRows = 200, maxCellChars = 1_000, maxResponseChars = 60_000)
    }

    @Test
    fun `a connection's overrides replace only the limits they name`() {
        LimitOverrides(maxRows = 50).over(Limits.DEFAULTS) shouldBe Limits.DEFAULTS.copy(maxRows = 50)
        LimitOverrides().over(Limits.DEFAULTS) shouldBe Limits.DEFAULTS
    }

    @Test
    fun `every limit must be a positive number`() {
        Limits
            .of(timeoutSeconds = 0, maxRows = 1, maxCellChars = 1, maxResponseChars = 1)
            .shouldBeInstanceOf<Outcome.Failure>()
            .error.message shouldBe "Invalid request: timeout_seconds must be a positive number, not 0"
        Limits
            .of(timeoutSeconds = 1, maxRows = -1, maxCellChars = 1, maxResponseChars = 1)
            .shouldBeInstanceOf<Outcome.Failure>()
        Limits
            .of(timeoutSeconds = 1, maxRows = 1, maxCellChars = 1, maxResponseChars = 1)
            .shouldBeInstanceOf<Outcome.Success<Limits>>()
    }

    @Test
    fun `a limit too large to be meant is refused before it overflows`() {
        Limits.of(30, Int.MAX_VALUE, 1_000, 60_000).shouldBeInstanceOf<Outcome.Failure>()
        Limits.of(Int.MAX_VALUE, 200, 1_000, 60_000).shouldBeInstanceOf<Outcome.Failure>()
    }
}
