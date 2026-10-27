package eu.taxido.mobile

import org.junit.rules.TestRule
import org.junit.AssumptionViolatedException
import org.junit.runners.model.Statement

/** Compose failure diagnostics can contain the whole contact/stop tree. Keep them out of logcat. */
class RidePrivacyRule : TestRule {
    var stage = "initial"
    override fun apply(base: Statement, description: org.junit.runner.Description) = object : Statement() {
        override fun evaluate() {
            try { base.evaluate() }
            catch (_: AssumptionViolatedException) { throw AssumptionViolatedException("Isolated I22 fixture required") }
            catch (error: Throwable) { throw AssertionError("I22 device gate failed at $stage (${error.javaClass.simpleName}); sensitive diagnostics redacted") }
        }
    }
}
