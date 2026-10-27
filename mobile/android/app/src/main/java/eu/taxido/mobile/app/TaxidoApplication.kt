package eu.taxido.mobile.app

import android.app.Application
import eu.taxido.mobile.BuildConfig
import eu.taxido.mobile.core.auth.AuthRepository
import eu.taxido.mobile.core.network.MobileHttpApi
import eu.taxido.mobile.core.security.androidSessionStore
import eu.taxido.mobile.core.security.AndroidAtomicBlob
import eu.taxido.mobile.core.security.AndroidSecretKeyProvider
import eu.taxido.mobile.feature.offers.DriverCommands
import eu.taxido.mobile.feature.offers.EncryptedCommandStore
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class TaxidoApplication : Application() {
    var push: eu.taxido.mobile.core.push.AndroidPush? = null
        private set
    var auth: AuthRepository? = null
        private set
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val driverCommands by lazy { DriverCommands(EncryptedCommandStore(
        AndroidAtomicBlob(File(noBackupFilesDir, "driver-command.v1")), AndroidSecretKeyProvider("taxido.driver-command.v1"))) }
    override fun onCreate() {
        super.onCreate()
        // Empty/invalid local configuration shows a setup screen, never a production fallback.
        if (BuildConfig.API_BASE_URL.isEmpty()) return
        val api = try { MobileHttpApi(BuildConfig.API_BASE_URL, BuildConfig.DEBUG) } catch (_: IllegalArgumentException) { return }
        auth = AuthRepository(api, androidSessionStore(this)).also { repository ->
            push = eu.taxido.mobile.core.push.AndroidPush(this, repository, api)
            scope.launch { repository.bootstrap() }
        }
    }
}
