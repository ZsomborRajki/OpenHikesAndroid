package app.openhikes.core.testing

/**
 * GPX files crowded with waypoints, for the per-file caps on places and photo markers
 * ([app.openhikes.core.model.GpxImportLimits]), which a file of 201 of either crosses.
 */
object CrowdedTrailFixture {
    const val TITLE = "Thumsee Crowded Trail"
    private const val SECONDS_PER_MINUTE = 60

    /**
     * A one-track GPX file along the Thumsee shore marking [placeCount] places (`Place 1`, …) and
     * [photoMarkerCount] photo markers, the way both apps write them: `<sym>Photo</sym>` beside a
     * `<time>`. [unreadablePlaceCount] more waypoints sit at coordinates no map has, which the parse
     * drops before any cap is spent. For the per-file waypoint caps, which a file of 201 crosses.
     */
    fun gpxBytes(placeCount: Int, photoMarkerCount: Int, unreadablePlaceCount: Int = 0): ByteArray {
        val places = (1..placeCount).joinToString("") { index ->
            """<wpt lat="47.7186" lon="12.8314"><name>Place $index</name></wpt>"""
        }
        val unreadable = (1..unreadablePlaceCount).joinToString("") { index ->
            """<wpt lat="123.0" lon="12.8314"><name>Nowhere $index</name></wpt>"""
        }
        val photos = (1..photoMarkerCount).joinToString("") { index ->
            val second = (index % SECONDS_PER_MINUTE).toString().padStart(2, '0')
            val minute = (index / SECONDS_PER_MINUTE).toString().padStart(2, '0')
            """<wpt lat="47.7190" lon="12.8310"><time>2026-07-01T08:$minute:${second}Z</time>""" +
                """<name>Photo</name><sym>Photo</sym></wpt>"""
        }
        return """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1" creator="OpenHikesTests" xmlns="http://www.topografix.com/GPX/1/1">
              $places$unreadable$photos
              <trk><name>$TITLE</name><trkseg>
                <trkpt lat="47.7184" lon="12.8318"/>
                <trkpt lat="47.7192" lon="12.8336"/>
                <trkpt lat="47.7201" lon="12.8352"/>
              </trkseg></trk>
            </gpx>
        """.trimIndent().encodeToByteArray()
    }
}
