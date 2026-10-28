package eu.taxido.mobile

import org.junit.runner.RunWith
import org.junit.runners.Suite

/** Isolated UI/security coverage; live HTTP suites run separately against their own fresh fixtures. */
@RunWith(Suite::class)
@Suite.SuiteClasses(AndroidLocationPermissionDeviceTest::class, LoginUiDeviceTest::class, SecureStorageDeviceTest::class,
    DriverUiDeviceTest::class, ActiveRideUiDeviceTest::class, NotificationUiDeviceTest::class, ShiftUiDeviceTest::class,
    NavigationUiDeviceTest::class)
class MN01UiDeviceSuite
