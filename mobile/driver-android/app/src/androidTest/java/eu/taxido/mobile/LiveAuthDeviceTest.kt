package eu.taxido.mobile

import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.app.TaxidoApplication
import eu.taxido.mobile.core.auth.AuthRepository
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.network.MobileHttpApi
import eu.taxido.mobile.core.security.*
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Explicit real-fixture gate. Missing private fixture is SKIP, never a mocked PASS. */
class LiveAuthDeviceTest {
    @Test fun realLoginRestartRotationMeLogoutAndAccountBoundary() = runBlocking {
        val fixture = DeviceFixture.load()
        assumeTrue("Isolated fixture required", fixture != null)
        val credentials = requireNotNull(fixture)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val keys = AndroidSecretKeyProvider("taxido.live-test.only")
        val store = EncryptedSessionStore(AndroidAtomicBlob(File(context.noBackupFilesDir, "live-test-refresh")), keys)
        val api = MobileHttpApi(BuildConfig.API_BASE_URL, true)
        try {
            val repo = AuthRepository(api, store)
            repo.login(credentials.getString("email"), credentials.getString("password"))
            assertEquals(SessionStatus.AUTHENTICATED, repo.state.value.status)
            val first = store.load()!!.token
            val restarted = AuthRepository(api, store); restarted.bootstrap()
            assertEquals(SessionStatus.AUTHENTICATED, restarted.state.value.status)
            assertNotEquals(first, store.load()!!.token)
            assertEquals(repo.state.value.identity, restarted.state.value.identity)
            val oldAccount = restarted.state.value.identity!!.accountId
            val oldEpoch = restarted.state.value.epoch
            restarted.logout(); assertNull(store.load()); assertNull(restarted.state.value.identity)
            restarted.login(credentials.getString("otherEmail"), credentials.getString("password"))
            assertEquals(SessionStatus.AUTHENTICATED, restarted.state.value.status)
            assertNotEquals(oldAccount, restarted.state.value.identity!!.accountId)
            assertTrue(restarted.state.value.epoch > oldEpoch)
            restarted.logout()
        } finally { store.clear(); keys.delete() }
    }
    @Test fun prepareProcessDeath() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("Host process-death gate only", args.getString("prepareDeath") == "yes")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repo = (context.applicationContext as TaxidoApplication).auth!!
        withTimeout(10000) { while (repo.state.value.status == SessionStatus.BOOTSTRAPPING) delay(10) }
        val credentials = requireNotNull(DeviceFixture.load())
        repo.login(credentials.getString("email"), credentials.getString("password"))
        assertEquals("Failure: ${repo.state.value.failure}", SessionStatus.AUTHENTICATED, repo.state.value.status)
        val store = androidSessionStore(context)
        when (args.getString("recovery")) {
            "ROTATING" -> store.save(store.load()!!.withRecovery(Recovery.ROTATING))
            "LOGOUT_PENDING" -> store.save(store.load()!!.withRecovery(Recovery.LOGOUT_PENDING))
        }
    }
}
