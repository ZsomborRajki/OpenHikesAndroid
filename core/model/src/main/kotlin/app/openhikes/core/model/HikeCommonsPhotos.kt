package app.openhikes.core.model

/**
 * Rules for the Wikimedia Commons photos a hike with none is given the first time its screen
 * opens: a GPX import, a drawn trail, or any hike in the library without photos is offered what
 * Commons has along its line, copied the way *Add to My Hikes* copies a curated trail's photos,
 * credited, and never offered for publishing (each copy carries a [HikePhotoLicense]).
 *
 * The question is asked once per hike, and answered only when Commons answered: with photos, or
 * with none after the whole line was asked about. An open without signal, or under Data Saver, is
 * not an answer, so the next open asks again. The answer is kept on the portable hike
 * ([Hike.commonsPhotosAsked]) so a restored library does not bring deleted photos back.
 *
 * What is sent: the middle and radius of up to [CommonsTrailPhotos.MAXIMUM_AREAS] stretches of the
 * hike's line, then Commons page ids, never who the hiker is.
 */
object HikeCommonsPhotos {
    /**
     * Whether [hike] is owed the question: not being recorded, a line to ask along, no photos,
     * and no answer from Commons yet.
     */
    fun isOwed(hike: Hike): Boolean =
        !hike.isRecording && !hike.commonsPhotosAsked && hike.route.size > 1 && hike.photos.isEmpty()

    /** The line a question is about: an edit, or a line from elsewhere, makes a new one. */
    fun lineRevision(route: List<RouteCoordinate>): String = TrailWalkRecord.routeRevision(route)
}
