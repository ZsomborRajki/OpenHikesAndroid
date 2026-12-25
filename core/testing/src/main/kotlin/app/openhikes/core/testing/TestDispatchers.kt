package app.openhikes.core.testing

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher

/**
 * Test dispatchers routing all lanes through a single [TestDispatcher].
 */
class TestDispatchers(val testDispatcher: TestDispatcher = StandardTestDispatcher()) {
    val io: CoroutineDispatcher = testDispatcher
    val default: CoroutineDispatcher = testDispatcher
    val main: CoroutineDispatcher = testDispatcher
}
