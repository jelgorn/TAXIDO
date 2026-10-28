package eu.taxido.mobile

import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject

/** Test APK only: synthetic secrets arrive via stdin, never runner arguments/logs. */
object DeviceFixture {
    fun load(): JSONObject? {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = context.noBackupFilesDir.resolve("i20-test-fixture.json")
        if (!file.exists()) return null
        val json = JSONObject(file.readText())
        require(json.getString("email").endsWith("@example.test") && json.getString("otherEmail").endsWith("@example.test"))
        return json
    }
}
