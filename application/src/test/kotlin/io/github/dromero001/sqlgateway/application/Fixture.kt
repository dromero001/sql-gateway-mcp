package io.github.dromero001.sqlgateway.application

import io.github.dromero001.sqlgateway.application.fakes.FakeClassifier
import io.github.dromero001.sqlgateway.application.fakes.FakeDatabase
import io.github.dromero001.sqlgateway.application.fakes.FixedClock
import io.github.dromero001.sqlgateway.application.fakes.RecordingAuditLog
import io.github.dromero001.sqlgateway.domain.ConnectionName
import io.github.dromero001.sqlgateway.domain.ConnectionProfile
import io.github.dromero001.sqlgateway.domain.Engine
import io.github.dromero001.sqlgateway.domain.Limits
import io.github.dromero001.sqlgateway.domain.Masker
import io.github.dromero001.sqlgateway.domain.MaskingRule
import io.github.dromero001.sqlgateway.domain.Outcome

/** The use cases wired to fakes of every port, with one PostgreSQL connection called "sales". */
class Fixture(
    limits: Limits = Limits(timeoutSeconds = 5, maxRows = 50, maxCellChars = 100, maxResponseChars = 10_000),
    masking: List<MaskingRule> = emptyList(),
) {
    val sales = name("sales")
    val profile = ConnectionProfile(sales, Engine.POSTGRESQL, "jdbc:postgresql://db/sales", limits, masking)
    val classifier = FakeClassifier()
    val database = FakeDatabase()
    val audit = RecordingAuditLog()
    val clock = FixedClock()
    val directory = ConnectionDirectory(listOf(profile))
    val useCases =
        UseCases.create(
            directory = directory,
            classifier = classifier,
            catalog = database,
            executor = database,
            audit = audit,
            clock = clock,
            masker = Masker(ByteArray(32)),
        )

    companion object {
        fun name(text: String) = (ConnectionName.parse(text) as Outcome.Success).value
    }
}
