package xtdb.metadata

import org.apache.arrow.vector.types.TimeUnit
import org.apache.arrow.vector.types.TimeUnit.*
import xtdb.arrow.*
import xtdb.time.MICRO_HZ
import xtdb.time.MILLI_HZ
import xtdb.time.NANO_HZ
import java.time.Duration

private val SECONDS_PER_DAY = Duration.ofDays(1).toSeconds()

private fun TimeUnit.toSeconds(value: Long) =
    when (this) {
        SECOND -> value.toDouble()
        MILLISECOND -> value / MILLI_HZ.toDouble()
        MICROSECOND -> value / MICRO_HZ.toDouble()
        NANOSECOND -> value / NANO_HZ.toDouble()
    }

internal fun DateDayVector.metaDouble(idx: Int) = (getInt(idx) * SECONDS_PER_DAY).toDouble()

internal fun DateMilliVector.metaDouble(idx: Int) = (getEpochDay(idx) * SECONDS_PER_DAY).toDouble()

internal fun TimestampLocalVector.metaDouble(idx: Int) = unit.toSeconds(getLong(idx))

internal fun TimestampTzVector.metaDouble(idx: Int) = unit.toSeconds(getLong(idx))

internal fun DurationVector.metaDouble(idx: Int) = unit.toSeconds(getLong(idx))

internal fun Time32Vector.metaDouble(idx: Int) =
    when (unit) {
        SECOND -> getInt(idx).toDouble()
        MILLISECOND -> getInt(idx) / (MILLI_HZ.toDouble())
        else -> error("invalid unit")
    }

internal fun Time64Vector.metaDouble(idx: Int) =
    getLong(idx) / when (unit) {
        MICROSECOND -> MICRO_HZ
        NANOSECOND -> NANO_HZ
        else -> error("unsupported unit")
    }.toDouble()
