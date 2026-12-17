package app.openhikes.core.testing

import app.openhikes.core.common.vectortile.MapboxVectorTile
import app.openhikes.core.common.vectortile.MvtFeature
import app.openhikes.core.common.vectortile.MvtGeometryType
import app.openhikes.core.common.vectortile.MvtLayer
import app.openhikes.core.common.vectortile.MvtValue
import app.openhikes.core.model.TileAddress
import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.roundToInt
import kotlin.math.tan

/**
 * Basemap tiles holding only a `places` layer of settlement labels, as the OpenHikes planet build
 * (Protomaps schema 4) writes them: `kind`, `kind_detail`, `name` and `name:<language>` on a point.
 */
object PlaceLabelTileFixture {
    private const val MOVE_TO_ONE_POINT = (1 and 0x7) or (1 shl 3)

    /** One label: [detail] is `city`, `town`, `village`, `hamlet`, `quarter`, `locality`, and so on. */
    class Label(
        val name: String,
        val detail: String,
        val latitude: Double,
        val longitude: Double,
        val kind: String = "locality",
        val names: Map<String, String> = emptyMap()
    )

    /** The raw MVT bytes of [address] with [labels], placed where their coordinates fall. */
    fun tileBytes(address: TileAddress, vararg labels: Label): ByteArray {
        val extent = MapboxVectorTile.DEFAULT_EXTENT
        val count = (1L shl address.z).toDouble()
        val features = labels.map { label ->
            val fx = (label.longitude + 180.0) / 360.0 * count
            val fy = (1.0 - asinh(tan(Math.toRadians(label.latitude))) / PI) / 2.0 * count
            val x = ((fx - address.x) * extent).roundToInt()
            val y = ((fy - address.y) * extent).roundToInt()
            MvtFeature(
                type = MvtGeometryType.POINT,
                properties = buildMap {
                    put("kind", MvtValue.Text(label.kind))
                    put("kind_detail", MvtValue.Text(label.detail))
                    put("name", MvtValue.Text(label.name))
                    label.names.forEach { (key, value) -> put(key, MvtValue.Text(value)) }
                },
                geometry = intArrayOf(MOVE_TO_ONE_POINT, zigZag(x), zigZag(y))
            )
        }
        val layer = MvtLayer(name = "places", extent = extent, features = features)
        return MapboxVectorTile.encode(MapboxVectorTile(layers = mapOf("places" to layer)))
    }

    private fun zigZag(value: Int): Int = (value shl 1) xor (value shr Int.SIZE_BITS - 1)
}
