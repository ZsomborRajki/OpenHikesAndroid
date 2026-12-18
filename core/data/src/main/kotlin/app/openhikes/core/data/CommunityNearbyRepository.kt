package app.openhikes.core.data

import app.openhikes.core.model.CommunityNearbyAnswer
import app.openhikes.core.model.CommunityNearbyMerge
import app.openhikes.core.model.CommunitySearchArea
import app.openhikes.core.model.CuratedTrailSource
import app.openhikes.core.model.PublishedHikeSource
import app.openhikes.core.model.PublishedListingsAnswer
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * The community list for an area: the hikes other hikers published, and the curated trails
 * filling in behind them, as one page ([CommunityNearbyMerge]).
 */
interface CommunityNearbyRepository {
    suspend fun nearby(area: CommunitySearchArea, limit: Int): CommunityNearbyAnswer
}

/**
 * Asks both sources at once and merges what they said. A build that cannot read published hikes
 * ([PublishedHikeSource.isConfigured] false) asks only for the curated trails, and lists them
 * with no word about the other half: nothing is sent to the public database, and nothing is
 * missing that the build could have shown. Hikers blocked on this device are left out of the
 * published half's request, so they never cost a row.
 */
@Singleton
class MergedCommunityNearbyRepository @Inject constructor(
    private val curatedTrailSource: CuratedTrailSource,
    private val publishedHikeSource: PublishedHikeSource,
    private val blockList: CommunityBlockListRepository
) : CommunityNearbyRepository {
    override suspend fun nearby(area: CommunitySearchArea, limit: Int): CommunityNearbyAnswer = coroutineScope {
        val published = async {
            if (publishedHikeSource.isConfigured) {
                publishedHikeSource.listings(area, limit, blockList.blockedAuthorIds())
            } else {
                PublishedListingsAnswer.Listings(emptyList())
            }
        }
        val curated = async { curatedTrailSource.trails(area, limit) }
        CommunityNearbyMerge.merged(published.await(), curated.await(), limit, area.center)
    }
}
