package eu.taxido.mobile

import org.junit.AssumptionViolatedException
import org.junit.rules.TestRule
import org.junit.runners.model.MultipleFailureException
import org.junit.runners.model.Statement

/** Diagnostics expose a stage and source line only; never Compose trees, messages, payloads or causes. */
class PushPrivacyRule : TestRule {
    var stage = "initial"
        set(value) { field = value; android.util.Log.i("MD01Gate", value) }
    override fun apply(base: Statement, description: org.junit.runner.Description) = object : Statement() {
        override fun evaluate() {
            try { base.evaluate() }
            catch (_: AssumptionViolatedException) { throw AssumptionViolatedException("Isolated MD01 fixture required") }
            catch (error: Throwable) {
                val errors = if (error is MultipleFailureException) error.failures else listOf(error)
                val codes = errors.map { e -> e.javaClass.simpleName + ":" + (e.stackTrace.firstOrNull { it.className.startsWith("eu.taxido.mobile.PushDeviceTest") }?.lineNumber ?: 0) +
                    ":" + e.stackTrace.firstOrNull()?.let { "${it.className}.${it.methodName}:${it.lineNumber}" } }
                throw AssertionError("MD01 device gate failed at $stage ($codes); sensitive diagnostics redacted")
            }
        }
    }
}
