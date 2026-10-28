package eu.taxido.mobile

import org.junit.runner.RunWith
import org.junit.runners.Suite

/** I20's own fixture supports these six tests; later live feature gates own their fixtures. */
@RunWith(Suite::class)
@Suite.SuiteClasses(LoginUiDeviceTest::class, LiveAuthDeviceTest::class, SecureStorageDeviceTest::class)
class I20DeviceSuite
