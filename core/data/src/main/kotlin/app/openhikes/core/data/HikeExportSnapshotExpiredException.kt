package app.openhikes.core.data

import java.io.IOException

/** A Save to Files request whose private snapshot or archive plan is no longer available. */
class HikeExportSnapshotExpiredException : IOException()
