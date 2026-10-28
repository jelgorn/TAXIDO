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
            catch (error: Throwable) {
                // Test-only, bounded state codes: never export the Compose tree, contact, IDs or coordinates.
                runCatching {
                    val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
                    val app = context.applicationContext as eu.taxido.mobile.app.TaxidoApplication
                    val session = app.auth?.state?.value
                    val shift = app.currentShift
                    java.io.File(context.noBackupFilesDir, "md02-auth-state.json").writeText(org.json.JSONObject(mapOf(
                        "stage" to stage, "session" to session?.status?.name, "sessionFailure" to session?.failure?.name,
                        "shiftPresent" to (shift != null))).toString())
                    if (shift != null) {
                        val field = shift.javaClass.getDeclaredField("ui").apply { isAccessible = true }
                        val ui = field.get(shift) as eu.taxido.mobile.feature.driver.DriverState
                        java.io.File(context.noBackupFilesDir, "md02-i22-state.json").writeText(org.json.JSONObject(mapOf(
                            "stage" to stage, "shift" to shift.state.value.status.name, "gps" to shift.location.state.value.status.name,
                            "fresh" to ui.fresh, "busy" to ui.busy, "pending" to ui.pending?.operation?.name,
                            "section" to ui.section.name, "active" to (ui.active != null), "ride" to ui.ride?.status?.name,
                            "contact" to (ui.contact != null), "contactFailure" to ui.contactFailure?.name,
                            "failure" to ui.failure?.name, "online" to ui.profile?.online,
                            "session" to session?.status?.name, "sessionFailure" to session?.failure?.name)).toString())
                    }
                }
                throw AssertionError("I22 device gate failed at $stage (${error.javaClass.simpleName}); sensitive diagnostics redacted")
            }
        }
    }
}
