package eu.taxido.customer

import org.junit.runner.RunWith
import org.junit.runners.Suite

@RunWith(Suite::class)
@Suite.SuiteClasses(CustomerUiDeviceTest::class, SecureStorageDeviceTest::class)
class CustomerUiSuite
