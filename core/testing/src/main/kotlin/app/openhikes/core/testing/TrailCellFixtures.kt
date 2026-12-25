package app.openhikes.core.testing

import app.openhikes.core.common.community.TrailCellFile
import app.openhikes.core.model.CuratedTrailBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RawTrailRelation
import app.openhikes.core.model.TrailCell
import app.openhikes.core.model.TrailCellGrid
import kotlin.math.roundToInt

fun TrailCellFile.Companion.fromRaw(
    relations: List<RawTrailRelation>,
    coordinateScale: Int = TrailCellFile.STANDARD_COORDINATE_SCALE
): TrailCellFile {
    val scale = coordinateScale.toDouble()
    return TrailCellFile(
        relations = relations.map { rel ->
            TrailCellFile.Relation(
                id = rel.relationId,
                tags = rel.tags,
                ways = rel.ways.map { way ->
                    TrailCellFile.Way(
                        role = way.role,
                        points = way.coordinates.map { coord ->
                            TrailCellFile.Point(
                                latitude = (coord.latitude * scale).roundToInt(),
                                longitude = (coord.longitude * scale).roundToInt()
                            )
                        }
                    )
                }
            )
        },
        coordinateScale = coordinateScale
    )
}

/** The cell in the fixture covering its sample point. */
fun TrailCellGrid.cellContaining(coordinate: GeoCoordinate): TrailCell = cellsReaching(
    CuratedTrailBoundingBox(coordinate.latitude, coordinate.longitude, coordinate.latitude, coordinate.longitude)
)
    .single { cell ->
        val area = bounds(cell)
        coordinate.latitude >= area.south &&
            coordinate.latitude < area.north &&
            coordinate.longitude >= area.west &&
            coordinate.longitude < area.east
    }
