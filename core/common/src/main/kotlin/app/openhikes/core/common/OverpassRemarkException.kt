package app.openhikes.core.common

/**
 * Thrown when Overpass answers HTTP `200` with a JSON `remark`, for trails and places alike: a quota
 * refusal, an aborted or busy query, or another failure on the server, never a complete result set.
 * [kind] tells these apart.
 */
class OverpassRemarkException(val remark: String) : Exception("Overpass remark: $remark") {
    val kind: OverpassRemarkKind = OverpassRemarkKind.classify(remark)
}
