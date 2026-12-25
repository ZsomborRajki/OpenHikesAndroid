package app.openhikes.core.data

import app.openhikes.core.testing.android.FakeHikeRepository
import kotlinx.coroutines.CoroutineDispatcher

/** [HikeRepositoryContract] kept by the fake every other test's library is. */
class FakeHikeRepositoryContractTest : HikeRepositoryContract() {
    override fun emptyLibrary(dispatcher: CoroutineDispatcher): HikeRepository = FakeHikeRepository()
}
