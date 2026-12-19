package app.openhikes.core.data

/**
 * Seam between repositories/location controllers and platform widget / Quick Settings tile refresh
 * APIs so background feeds never depend on Glance or `TileService` and tests stay deterministic.
 */
interface WidgetUpdateDispatcher {
    /**
     * Unconditionally requests a home screen widget redraw (used by recording, weather, pin, and
     * unit changes that alter what the widget displays).
     */
    fun requestTrailWidgetUpdate()

    /**
     * Requests a home screen widget redraw only when no recording currently owns the widget.
     *
     * Trail snapshots are still written before calling this so ending a recording restores the
     * up-to-date selected trail immediately; only redundant redraws during a recording are skipped.
     *
     * @return `true` if a redraw was requested, `false` if suppressed by an active recording.
     */
    suspend fun requestTrailWidgetUpdateUnlessRecording(): Boolean

    /**
     * Redraws the widgets that lead with a recording's running clock, where any is placed, so the
     * clock reads the minute that has just begun. Nothing new is written for it.
     */
    fun requestRecordingClockRedraw()

    /**
     * Whether a Trail or Trail Stats widget is on a home screen, so writes that only keep a placed
     * widget current can be skipped when none is. A widget placed later catches up as it is first
     * drawn.
     */
    suspend fun isTrailWidgetPlaced(): Boolean

    /**
     * Requests a Quick Settings tile refresh when recording availability or phase changes.
     */
    fun requestQuickSettingsTileUpdate()

    /**
     * Schedules a one-shot background redraw at [expiresAtEpochMillis] so an expired temperature
     * disappears from the widget on time.
     */
    fun scheduleWeatherExpiryRefresh(expiresAtEpochMillis: Long)

    /**
     * Cancels any previously scheduled weather-expiry widget redraw.
     */
    fun cancelWeatherExpiryRefresh()
}

/**
 * Inert [WidgetUpdateDispatcher] for isolated unit tests that do not assert widget redraws.
 */
object NoOpWidgetUpdateDispatcher : WidgetUpdateDispatcher {
    override fun requestTrailWidgetUpdate() = Unit

    override suspend fun requestTrailWidgetUpdateUnlessRecording(): Boolean = false

    override fun requestRecordingClockRedraw() = Unit

    override suspend fun isTrailWidgetPlaced(): Boolean = false

    override fun requestQuickSettingsTileUpdate() = Unit

    override fun scheduleWeatherExpiryRefresh(expiresAtEpochMillis: Long) = Unit

    override fun cancelWeatherExpiryRefresh() = Unit
}
