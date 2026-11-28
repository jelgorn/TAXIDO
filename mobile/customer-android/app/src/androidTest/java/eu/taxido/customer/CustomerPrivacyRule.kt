package eu.taxido.customer

import org.junit.rules.TestRule
import org.junit.runners.model.Statement

/** Compose trees may contain PII. Report only a fixed stage and exception type to instrumentation. */
class CustomerPrivacyRule : TestRule {
    var stage = "initial"
    override fun apply(base: Statement, description: org.junit.runner.Description) = object : Statement() {
        override fun evaluate() {
            try { base.evaluate() }
            catch (_: org.junit.AssumptionViolatedException) { throw org.junit.AssumptionViolatedException("Opt-in I23 fixture required") }
            catch (error: Throwable) {
                val type = if (androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("demo08Push") == "yes") {
                    (if (error is org.junit.runners.model.MultipleFailureException) error.failures else listOf(error)).joinToString { failure ->
                        val frame = failure.stackTrace.firstOrNull { it.className.startsWith("eu.taxido.customer") }
                        "${failure.javaClass.simpleName} at ${frame?.methodName}:${frame?.lineNumber}"
                    }
                } else error.javaClass.simpleName
                throw AssertionError("I23 device failure at $stage ($type); diagnostics redacted")
            }
        }
    }
}
