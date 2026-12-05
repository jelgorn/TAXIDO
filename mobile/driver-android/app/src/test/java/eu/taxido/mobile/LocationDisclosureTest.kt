package eu.taxido.mobile

import eu.taxido.mobile.core.location.LocationDisclosure
import eu.taxido.mobile.core.location.PermissionRecovery
import eu.taxido.mobile.core.location.permissionRecovery
import eu.taxido.mobile.core.security.AtomicBlob
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class LocationDisclosureTest {
    @Test fun precisionDenialOneTimeExpiryAndPermanentDenialUseContextualRecovery() {
        for (requested in listOf(false, true)) for (rationale in listOf(false, true))
            assertEquals(PermissionRecovery.READY, permissionRecovery(true, requested, rationale))
        assertEquals(PermissionRecovery.REQUEST, permissionRecovery(false, false, false))
        assertEquals(PermissionRecovery.REQUEST, permissionRecovery(false, true, true))
        assertEquals(PermissionRecovery.SETTINGS, permissionRecovery(false, true, false))
    }
    private class Blob : AtomicBlob {
        var bytes: ByteArray? = null
        override fun read() = bytes
        override fun replace(bytes: ByteArray) { this.bytes = bytes }
        override fun delete() { bytes = null }
    }
    @Test fun accountPurposeAndOptionalChoiceNeverRepresentAnActiveShift() {
        val blob = Blob(); val account = UUID.randomUUID()
        val disclosure = LocationDisclosure(blob, account, true)
        assertNull(disclosure.choice()); assertFalse(disclosure.permissionRequested())
        disclosure.acknowledge(false); assertEquals(false, disclosure.choice())
        disclosure.requested(); assertTrue(disclosure.permissionRequested())
        assertEquals(false, LocationDisclosure(blob, account, true).choice())
        assertNull(LocationDisclosure(blob, UUID.randomUUID(), true).choice())
        assertFalse(LocationDisclosure(blob, UUID.randomUUID(), true).permissionRequested())
        assertNull(LocationDisclosure(blob, account, false).choice())
        disclosure.acknowledge(true); assertEquals(true, disclosure.choice())
        assertFalse(blob.bytes!!.toString(Charsets.UTF_8).contains("active"))
    }
    @Test fun automaticSharingRequiresItsOwnDisclosureAndDoesNotSaveAnOptIn() {
        val blob = Blob()
        val account = UUID.randomUUID()
        val legacy = LocationDisclosure(blob, account, true)
        legacy.acknowledge(true)
        val automatic = LocationDisclosure(blob, account, true, automaticRideTracking = true)
        assertNull(automatic.choice())
        automatic.acknowledge(true)
        assertEquals(false, automatic.choice())
        assertNull(legacy.choice())
        assertNull(LocationDisclosure(blob, UUID.randomUUID(), true, automaticRideTracking = true).choice())
    }

    @Test fun unavailablePurposeCannotBeOptedInAndCorruptionRequiresNewDisclosure() {
        val blob = Blob(); val disclosure = LocationDisclosure(blob, UUID.randomUUID(), false)
        disclosure.acknowledge(true); assertEquals(false, disclosure.choice())
        blob.bytes = "corrupt".toByteArray(); assertNull(disclosure.choice())
    }
    @Test fun malformedStoredFieldsFailClosedWithoutCrashingSetup() {
        val blob = Blob(); val account = UUID.randomUUID()
        val disclosure = LocationDisclosure(blob, account, true)
        for (fields in listOf("\"purpose\":{},\"requested\":[]", "\"purpose\":\"dispatch+optional-ride-v1\",\"customer\":{}")) {
            blob.bytes = "{\"account\":\"$account\",$fields}".toByteArray()
            assertNull(disclosure.choice()); assertFalse(disclosure.permissionRequested())
        }
    }
}
