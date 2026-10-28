package eu.taxido.mobile

import org.junit.runner.RunWith
import org.junit.runners.Suite

@RunWith(Suite::class)
@Suite.SuiteClasses(AndroidLocationPermissionDeviceTest::class, ActiveRideUiDeviceTest::class, LiveActiveRideDeviceTest::class)
class I22DeviceSuite
