package eu.taxido.mobile

import androidx.lifecycle.viewModelScope
import eu.taxido.mobile.core.network.*
import eu.taxido.mobile.core.security.*
import eu.taxido.mobile.feature.offers.*
import eu.taxido.mobile.feature.driver.DriverViewModel
import eu.taxido.mobile.core.location.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CommandIoDispatcherTest {
    @Test fun defaultOwnerMovesEncryptedReadWriteAndClearOffCaller() = runBlocking {
        val caller = Thread.currentThread()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        var ciphertext: ByteArray? = null
        val trace = mutableListOf<String>()
        fun record(operation: String) {
            assertNotSame("Blocking operation on caller: $operation", caller, Thread.currentThread())
            trace += operation
        }
        val keys = object : SecretKeyProvider {
            override fun get() = key.also { record("key") }
            override fun delete() { fail("Command store must not delete the session key") }
        }
        val blob = object : AtomicBlob {
            override fun read() = ciphertext.also { record("read") }
            override fun replace(bytes: ByteArray) { record("write"); ciphertext = bytes }
            override fun delete() { record("clear"); ciphertext = null }
        }
        val (repo, api) = DriverFixtures.repository()
        val store = EncryptedCommandStore(blob, keys)
        api.onMutation = {
            assertEquals(DriverFixtures.intent(), store.load())
            assertTrue(trace.contains("write"))
        }
        val owner = DriverCommands(store)
        owner.execute(repo, DriverFixtures.intent())
        owner.hasPending(repo)
        owner.restore(repo)
        assertTrue(trace.containsAll(listOf("read", "key", "write", "clear")))
        assertEquals(1, api.calls.count { it.method == "POST" })
        assertNull(ciphertext)
    }

    @Test fun journalKeepsTheIncidentConfirmationAcrossProcessDeath() {
        var ciphertext: ByteArray? = null
        val key = javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val keys = object : SecretKeyProvider {
            override fun get() = key
            override fun delete() { fail("Command store must not delete the session key") }
        }
        val blob = object : AtomicBlob {
            override fun read() = ciphertext
            override fun replace(bytes: ByteArray) { ciphertext = bytes }
            override fun delete() { ciphertext = null }
        }
        for (incident in listOf(true, false)) {
            val intent = DriverFixtures.intent(DriverOperation.ABORT).copy(incident = incident)
            EncryptedCommandStore(blob, keys).save(intent)
            assertEquals(intent, EncryptedCommandStore(blob, keys).load())
        }
    }

    @Test fun blockedDefaultWriteKeepsCallerResponsiveAndCancellationNeverPosts() = runBlocking {
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { main ->
            for (operation in listOf(DriverOperation.ACCEPT, DriverOperation.DECLINE)) for (change in listOf("cancel", "account", "logout", "epoch")) {
                val intent = DriverFixtures.intent(operation)
                val (repo, api) = DriverFixtures.repository()
                val entered = CompletableDeferred<Unit>()
                val release = CountDownLatch(1)
                val backing = DriverFixtures.Store()
                val store = object : PendingCommandStore by backing {
                    override fun save(value: PendingCommand) {
                        entered.complete(Unit)
                        check(release.await(5, TimeUnit.SECONDS))
                        backing.save(value)
                    }
                }
                val owner = DriverCommands(store)
                val action = async(main) { try { owner.execute(repo, intent) } catch (e: AuthException) { e.failure } }
                try {
                    withTimeout(2000) { entered.await() }
                    withTimeout(1000) { withContext(main) { assertFalse(action.isCompleted) } }
                    assertTrue(owner.hasPending(repo))
                    try { owner.execute(repo, intent); fail("Concurrent duplicate was accepted") }
                    catch (e: AuthException) { assertEquals(Failure.CONFLICT, e.failure) }
                    when (change) {
                        "account" -> {
                            api.identity = DriverFixtures.identity.copy(accountId = DriverFixtures.vehicle)
                            repo.auth.revalidate()
                        }
                        "logout" -> repo.auth.logout()
                        "epoch" -> repo.auth.login("synthetic@example.test", "test-only")
                        else -> action.cancel()
                    }
                } finally { release.countDown() }
                if (change != "cancel") assertEquals(Failure.STALE, action.await()) else action.join()
                assertEquals(intent, backing.value)
                assertTrue(api.calls.none { it.method == "POST" })
            }
        }
    }

    @Test fun mainViewModelConfirmationKeepsUiResponsiveUntilDurableWriteCompletes() = runBlocking {
        for (slowKey in listOf(false, true)) Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { main ->
            Dispatchers.setMain(main)
            val mainThread = withContext(main) { Thread.currentThread() }
            val entered = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
            fun block() {
                assertNotSame(mainThread, Thread.currentThread())
                entered.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS))
            }
            var ciphertext: ByteArray? = null
            val blob = object : AtomicBlob {
                override fun read() = ciphertext
                override fun replace(bytes: ByteArray) { if (!slowKey) block(); ciphertext = bytes }
                override fun delete() { ciphertext = null }
            }
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val keys = object : SecretKeyProvider {
                override fun get(): javax.crypto.SecretKey {
                    if (slowKey) block()
                    return key
                }
                override fun delete() { fail() }
            }
            val store = EncryptedCommandStore(blob, keys)
            val (repo, api) = DriverFixtures.repository()
            api.onMutation = { assertEquals(DriverFixtures.offer, store.load()?.offerId) }
            val model = DriverViewModel(repo, DriverCommands(store),
                object : ForegroundLocationSource { override fun events() = emptyFlow<LocationEvent>() },
                DriverLocationTest.Clock())
            try {
                withContext(main) { model.foreground(true, false, false) }
                withTimeout(2000) { model.state.first { it.fresh } }
                withContext(main) { model.selectOffer(DriverFixtures.offer) }
                withTimeout(2000) { model.state.first { it.detail != null && !it.refreshing } }
                withContext(main) { model.decideOffer(DriverFixtures.offer, DriverOperation.ACCEPT) }
                withTimeout(2000) { entered.await() }
                withTimeout(1000) { withContext(main) {
                    assertTrue(model.state.value.busy)
                    model.decideOffer(DriverFixtures.offer, DriverOperation.ACCEPT)
                } }
                assertTrue(api.calls.none { it.method == "POST" })
                release.countDown()
                withTimeout(2000) { model.state.first { it.accepted != null && !it.busy } }
                assertEquals(1, api.calls.count { it.method == "POST" })
            } finally {
                release.countDown()
                withContext(main) { model.foreground(false, false, false) }
                model.viewModelScope.coroutineContext[Job]!!.cancelAndJoin()
                model.viewModelScope.cancel()
                Dispatchers.resetMain()
            }
        }
    }

    @Test fun alreadyCancelledCallerNeverTouchesStorageOrHttp() = runBlocking {
        val backing = DriverFixtures.Store()
        val store = object : PendingCommandStore by backing {
            override fun load(): PendingCommand? { fail("Cancelled caller reached storage"); return null }
            override fun save(value: PendingCommand) { fail("Cancelled caller persisted") }
        }
        val (repo, api) = DriverFixtures.repository()
        val action = launch(start = CoroutineStart.UNDISPATCHED) {
            currentCoroutineContext().cancel()
            DriverCommands(store).execute(repo, DriverFixtures.intent())
        }
        action.join()
        assertNull(backing.value)
        assertTrue(api.calls.isEmpty())
    }

    @Test fun viewModelRecoveryReadNeverBlocksItsMainDispatcher() = runBlocking {
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { main ->
            Dispatchers.setMain(main)
            val release = CountDownLatch(1)
            val entered = CompletableDeferred<Unit>()
            val (repo, api) = DriverFixtures.repository()
            val store = object : PendingCommandStore by DriverFixtures.Store() {
                override fun load(): PendingCommand? {
                    entered.complete(Unit)
                    check(release.await(5, TimeUnit.SECONDS))
                    return null
                }
            }
            val model = DriverViewModel(repo, DriverCommands(store),
                object : ForegroundLocationSource { override fun events() = emptyFlow<LocationEvent>() },
                DriverLocationTest.Clock())
            try {
                withContext(main) { model.foreground(true, false, false) }
                withTimeout(2000) { entered.await() }
                withTimeout(1000) { withContext(main) { model.foreground(false, false, false) } }
            } finally {
                release.countDown()
                withContext(main) { model.foreground(false, false, false) }
                model.viewModelScope.coroutineContext[Job]!!.cancelAndJoin()
                model.viewModelScope.cancel()
                Dispatchers.resetMain()
            }
            assertTrue(api.calls.none { it.method == "POST" })
        }
    }

    @Test fun encryptionFailureNeverReplacesOrDispatches() = runBlocking {
        val blob = object : AtomicBlob {
            override fun read(): ByteArray? = null
            override fun replace(bytes: ByteArray) { fail("Encryption failure reached durable replacement") }
            override fun delete() { fail("Encryption failure cleared the store") }
        }
        val keys = object : SecretKeyProvider {
            override fun get(): javax.crypto.SecretKey = throw java.security.GeneralSecurityException("controlled")
            override fun delete() { fail() }
        }
        val (repo, api) = DriverFixtures.repository()
        try {
            DriverCommands(EncryptedCommandStore(blob, keys)).execute(repo, DriverFixtures.intent())
            fail("Expected storage failure")
        } catch (e: AuthException) { assertEquals(Failure.STORAGE, e.failure) }
        assertTrue(api.calls.none { it.method == "POST" })
    }
}
