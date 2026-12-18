package app.openhikes.core.testing

import app.openhikes.core.common.AppReviewPrompt
import app.openhikes.core.model.AppReviewMoment
import javax.inject.Inject
import javax.inject.Singleton

/**
 * In-memory [AppReviewPrompt] that records every moment asked for, so no test and no UI-test
 * launch ever reaches the store's rating prompt.
 */
@Singleton
class FakeAppReviewPrompt @Inject constructor() : AppReviewPrompt {
    private val askedMoments = mutableListOf<AppReviewMoment>()

    /** Every moment asked for, oldest first. */
    val asked: List<AppReviewMoment>
        get() = synchronized(askedMoments) { askedMoments.toList() }

    override fun ask(moment: AppReviewMoment) {
        synchronized(askedMoments) { askedMoments += moment }
    }

    fun clear() {
        synchronized(askedMoments) { askedMoments.clear() }
    }
}
