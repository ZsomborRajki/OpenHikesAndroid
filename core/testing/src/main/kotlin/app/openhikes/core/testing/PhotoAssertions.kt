package app.openhikes.core.testing

import app.openhikes.core.model.HikePhoto

val HikePhoto.isOwn: Boolean
    get() = importedFromListingId == null && license == null
