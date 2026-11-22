package eu.taxido.mobile

import org.junit.runner.RunWith
import org.junit.runners.Suite

/** One runner argument on Windows, preserving permission-test ordering and including every test class. */
@RunWith(Suite::class)
@Suite.SuiteClasses(AndroidLocationPermissionDeviceTest::class, DriverUiDeviceTest::class, LoginUiDeviceTest::class,
    LiveAuthDeviceTest::class, LiveDriverDeviceTest::class, SecureStorageDeviceTest::class)
class I21DeviceSuite
