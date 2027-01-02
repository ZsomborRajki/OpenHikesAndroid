package app.openhikes.core.model

import kotlinx.serialization.Serializable

/**
 * A severe-weather warning as its notification carries it: what the authority said ([alert]), where
 * and when that was checked ([origin]), and what the notification called the place, if anything.
 *
 * It is all a tap needs to show the warning, so the warning is found whatever the app remembers:
 * after Android ended the process, without a connection, and once the hiker or the forecast has
 * moved on to another place.
 */
@Serializable
data class OpenedWeatherWarning(
    val alert: WeatherAlertSummary,
    val origin: WeatherAlertOrigin,
    val placeName: String? = null
) {
    val id: String
        get() = alert.id

    val severity: WeatherAlertSeverity
        get() = alert.severity

    val grade: WeatherIssueGrade
        get() = WeatherIssueGrade(id, severity)

    /** This issue and the earlier ones it replaces. */
    val issueIds: Set<String>
        get() = alert.replacesIds.toSet() + id

    /**
     * When it is over by the clock of its check, as far as the device knows without another: at the
     * end the authority gave (see [WeatherAlertOrigin.endOf]), or a day after the check for want of one.
     */
    val endEpochMillis: Long
        get() = endAt(origin.checkedAtEpochMillis)

    /** [endEpochMillis] by the clock as it is at [asOfEpochMillis], which may have been set back since. */
    fun endAt(asOfEpochMillis: Long): Long = alert.endsAtEpochMillis?.let { origin.endOf(it, asOfEpochMillis) }
        ?: (origin.madeAt(asOfEpochMillis) + UNDATED_WARNING_MILLIS)

    /**
     * Whether the warning check behind [reading] lists this warning, or an update of it, as standing
     * at [asOfEpochMillis]. `null` when that check has no say in it: it was made before this one,
     * covers another place, or found no authority to ask.
     */
    fun isListedBy(reading: StoredWeatherReading, asOfEpochMillis: Long): Boolean? {
        val check = reading.effectiveAlertOrigin
        val hasSay = check != null &&
            check.recencyAt(asOfEpochMillis) >= origin.recencyAt(asOfEpochMillis) &&
            check.covers(origin.coordinate) &&
            reading.snapshot.alerts != WeatherAlerts.Unavailable
        return if (hasSay) reading.snapshot.holdsWarning(this, asOfEpochMillis) else null
    }

    /**
     * Whether this warning still stands at [asOfEpochMillis] as far as the device knows: by the
     * newest of [readings] with a say in it, and otherwise until [endAt].
     */
    fun standsAt(asOfEpochMillis: Long, readings: Collection<StoredWeatherReading> = emptyList()): Boolean = readings
        .filter { isListedBy(it, asOfEpochMillis) != null }
        .maxByOrNull { it.effectiveAlertOrigin?.recencyAt(asOfEpochMillis) ?: Long.MIN_VALUE }
        ?.let { isListedBy(it, asOfEpochMillis) }
        ?: (asOfEpochMillis < endAt(asOfEpochMillis))

    /**
     * This warning as the check behind [reading] lists it at [asOfEpochMillis]: the issue that
     * updates it, or the same one with another end, as of that check. Of several it is the worst, and
     * then the one that lasts longest. It is still about the place this one was raised for, wherever
     * within its reach that check was made. A successful check advances the time even for an unchanged issue.
     *
     * An authority may name only the issue before in each update, so a warning that is followed over
     * several has to become the newest one to be found in the next.
     */
    fun updatedBy(reading: StoredWeatherReading, asOfEpochMillis: Long): OpenedWeatherWarning {
        val check = reading.effectiveAlertOrigin
        if (check == null || isListedBy(reading, asOfEpochMillis) != true) return this
        return updatedBy(reading.snapshot.standingIssuesOf(this, asOfEpochMillis), check)
    }

    /** Picks the longest lasting of the worst standing branches eligible to carry this warning. */
    fun updatedBy(branches: List<WeatherAlertSummary>, check: WeatherAlertOrigin): OpenedWeatherWarning {
        val asOfCheck = check.copy(coordinate = origin.coordinate)
        val current = branches
            .map { copy(alert = it, origin = asOfCheck) }
            .maxWith(issueOrder)
        val isUnchanged = current.id == id &&
            current.severity == severity &&
            current.alert.endsAtEpochMillis == alert.endsAtEpochMillis
        return if (isUnchanged) copy(origin = asOfCheck) else current
    }

    /**
     * [reading]'s snapshot with this warning among its warnings: as it is where its own check has a
     * say, and otherwise with this warning tied to the check it came from.
     */
    fun shownIn(reading: StoredWeatherReading, asOfEpochMillis: Long): WeatherSnapshot =
        if (isListedBy(reading, asOfEpochMillis) != null) {
            reading.snapshot
        } else {
            reading.snapshot.copy(alerts = WeatherAlerts.Active(listOf(alert)), alertOrigin = origin)
        }
}

private val issueOrder = compareBy<OpenedWeatherWarning>({ it.severity.rank }, { it.endEpochMillis })

private const val UNDATED_WARNING_MILLIS = 24 * 60 * 60 * 1_000L

/**
 * The last severe-weather warning a notification was posted for, kept until it is over so that a
 * process started later can take the notification down once the warning is withdrawn or has ended,
 * and does not announce again a warning the hiker has opened ([isRead]).
 */
@Serializable
data class PostedWeatherWarning(
    val warning: OpenedWeatherWarning,
    val isRead: Boolean = false,
    /** The opened ID first, then revisions and milder parts in first-observed order for [WeatherAlertWatch]. */
    val history: List<WeatherIssueGrade> = emptyList(),
    /** The longest severe sibling, only if it outlasts the worst (extreme) branch. */
    val survivor: WeatherAlertSummary? = null,
    /** Replacements within [history]. Older files have only grades, without branch information. */
    val parents: Map<String, Set<String>>? = null,
    /** Only the opened branch's worst and longer-lived issues missing from [warning] and [survivor]. */
    val openedBranch: List<WeatherAlertSummary> = emptyList()
) {
    /** Advancing time alone can change which branch to show, without extending either alert. */
    fun standingAt(now: Long): PostedWeatherWarning? {
        val remaining = openedBranch.filter { warning.copy(alert = it).standsAt(now) }
        if (warning.standsAt(now)) return if (remaining == openedBranch) this else copy(openedBranch = remaining)
        return survivor?.let { warning.copy(alert = it) }
            ?.takeIf { it.standsAt(now) }
            ?.let { copy(warning = it, survivor = null, openedBranch = remaining) }
    }

    /** A later check of the opened issue overrides the original end, even after its forecast is gone. */
    fun hasSuperseded(tap: OpenedWeatherWarning, now: Long): Boolean = isRead &&
        history.firstOrNull()?.id == tap.id &&
        warning.origin.covers(tap.origin.coordinate) &&
        warning.origin.recencyAt(now) > tap.origin.recencyAt(now)

    fun matchesTap(tap: OpenedWeatherWarning): Boolean = forTap(tap) != null

    /** Follow a tap down its own branch, never across to an unrelated sibling. */
    fun forTap(tap: OpenedWeatherWarning): OpenedWeatherWarning? {
        if (!warning.origin.covers(tap.origin.coordinate)) return null
        return (listOfNotNull(warning.alert, survivor) + openedBranch)
            .filter { alert ->
                alert.severity.rank <= tap.severity.rank &&
                    (tap.id in alert.replacesIds || descendsFrom(alert.id, tap.id))
            }
            .map { warning.copy(alert = it) }
            .maxWithOrNull(issueOrder)
    }

    private fun descendsFrom(id: String, ancestor: String): Boolean {
        val links = parents ?: return id == ancestor || history.any { it.id == ancestor }
        val seen = mutableSetOf<String>()
        fun visit(issue: String): Boolean = issue == ancestor ||
            (seen.add(issue) && links[issue].orEmpty().any(::visit))
        return visit(id)
    }

    /**
     * The first grade belongs to the actual tap. Shared predecessors qualify other branches for
     * the overall warning, but only descendants of that ID can answer the original tap.
     */
    fun following(
        standing: List<WeatherAlertSummary>,
        check: WeatherAlertOrigin,
        observed: Map<String, WeatherIssueGrade>,
        replacements: Map<String, Set<String>>
    ): PostedWeatherWarning {
        val grades = observed.toMutableMap()
        val links = replacements.toMutableMap()
        val current = warning.updatedBy(standing, check)
        val issues = standing.map { current.copy(alert = it) }
        val overall = issues.leaders()
        val openedId = grades.keys.first()
        val related = copy(parents = links)
        val extra = issues.filter { related.descendsFrom(it.id, openedId) }
            .leaders().filterNot { branch -> overall.any { it.id == branch.id } }
        val protectedIds = (overall + extra).mapTo(mutableSetOf(openedId)) { it.id }
        trimHistory(grades, links, protectedIds)
        return PostedWeatherWarning(
            warning = current,
            isRead = true,
            history = grades.values.toList(),
            survivor = overall.getOrNull(1)?.alert,
            parents = links.filterKeys { it in grades }.mapValues { it.value.intersect(grades.keys) },
            openedBranch = extra.map { it.alert }
        )
    }

    /** Only the worst and the one that outlasts it can ever lead without another check. */
    private fun List<OpenedWeatherWarning>.leaders(): List<OpenedWeatherWarning> {
        val worst = maxWithOrNull(issueOrder) ?: return emptyList()
        val longest = maxBy { it.endEpochMillis }
        return listOfNotNull(worst, longest.takeIf { it.endEpochMillis > worst.endEpochMillis })
    }

    /** Bridge a removed link to the ancestors still in the history, without changing grade order. */
    private fun trimHistory(
        grades: MutableMap<String, WeatherIssueGrade>,
        links: MutableMap<String, Set<String>>,
        protectedIds: Set<String>
    ) {
        val excess = grades.size - WeatherAlertPolicy.REMEMBERED_ALERT_LIMIT
        if (excess <= 0) return
        for (id in grades.keys.filterNot { it in protectedIds }.take(excess)) {
            grades.remove(id)
            val ancestors = links.remove(id).orEmpty() - id
            links.replaceAll { _, ids -> if (id in ids) ids - id + ancestors else ids }
        }
    }
}

/** All a watch needs from an earlier issue of the standing warning. */
@Serializable
data class WeatherIssueGrade(val id: String, val severity: WeatherAlertSeverity)
