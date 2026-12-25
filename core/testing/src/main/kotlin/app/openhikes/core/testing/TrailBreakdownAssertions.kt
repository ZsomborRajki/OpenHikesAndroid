package app.openhikes.core.testing

import app.openhikes.core.model.TrailBreakdown
import app.openhikes.core.model.TrailCategory

fun <C : TrailCategory> TrailBreakdown<C>.metersFor(category: C): Double =
    shares.firstOrNull { it.category == category }?.meters ?: 0.0
