package berlin.cinema.domain

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.datetime.todayIn
import kotlin.time.Clock
import kotlin.time.Instant

/** The only time zone this service knows. All dates and wall-clock times are Berlin time. */
val BerlinZone: TimeZone = TimeZone.of("Europe/Berlin")

fun Instant.toBerlinDateTime(): LocalDateTime = toLocalDateTime(BerlinZone)

fun Clock.todayInBerlin(): LocalDate = todayIn(BerlinZone)
