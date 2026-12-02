package xtdb.metadata

import org.apache.arrow.memory.BufferAllocator
import org.apache.arrow.vector.types.TimeUnit
import org.apache.arrow.vector.types.TimeUnit.*
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import xtdb.arrow.*
import xtdb.test.AllocatorResolver
import java.time.ZoneId

@ExtendWith(AllocatorResolver::class)
class MetaDoubleTest {

    private fun <V : Vector> V.metaDoubles(raws: List<Long>, read: V.(Int) -> Double): List<Double> =
        use { vec ->
            raws.forEach { vec.writeLong(it) }
            raws.indices.map { vec.read(it) }
        }

    private val epochCases: Map<TimeUnit, List<Pair<Long, Double>>> = mapOf(
        SECOND to listOf(1_684_281_600L to 1.6842816E9, -1L to -1.0, 0L to 0.0),
        MILLISECOND to listOf(1_684_281_600_123L to 1.684281600123E9, -1_500L to -1.5),
        MICROSECOND to listOf(1_684_281_600_123_456L to 1.684281600123456E9, -1_500_001L to -1.500001),
        NANOSECOND to listOf(1_684_281_600_123_456_789L to 1.6842816001234567E9, -1_500_000_001L to -1.500000001),
    )

    private fun <V : Vector> assertEpochSeconds(open: (TimeUnit) -> V, read: V.(Int) -> Double) {
        for ((unit, cases) in epochCases) {
            assertEquals(cases.map { it.second }, open(unit).metaDoubles(cases.map { it.first }, read), "$unit")
        }
    }

    @Test
    fun `a date-day row is its day's epoch seconds`(al: BufferAllocator) {
        DateDayVector(al, false).use { vec ->
            listOf(19_494, -1, 0).forEach { vec.writeInt(it) }
            assertEquals(listOf(1.6842816E9, -86_400.0, 0.0), (0 until 3).map { vec.getMetaDouble(it) })
        }
    }

    @Test
    fun `a date-milli row is its day's epoch seconds, flooring the time of day away`(al: BufferAllocator) {
        assertEquals(
            listOf(1.6842816E9, -86_400.0, -172_800.0, 0.0),
            DateMilliVector(al, false)
                .metaDoubles(listOf(1_684_281_600_123L, -1L, -86_400_001L, 0L), DateMilliVector::getMetaDouble)
        )
    }

    @Test
    fun `a timestamp-local row is its epoch seconds in every unit`(al: BufferAllocator) =
        assertEpochSeconds({ TimestampLocalVector(al, false, it) }, TimestampLocalVector::getMetaDouble)

    @Test
    fun `a timestamp-tz row is its epoch seconds in every unit, whatever its zone`(al: BufferAllocator) =
        assertEpochSeconds(
            { TimestampTzVector(al, false, it, ZoneId.of("America/New_York")) },
            TimestampTzVector::getMetaDouble
        )

    @Test
    fun `a duration row is its length in seconds in every unit`(al: BufferAllocator) =
        assertEpochSeconds({ DurationVector(al, false, it) }, DurationVector::getMetaDouble)

    @Test
    fun `a time32 row is its seconds of the day, and a sub-millisecond unit is refused`(al: BufferAllocator) {
        assertEquals(
            listOf(45_296.0, 0.0),
            Time32Vector(al, false, SECOND).metaDoubles(listOf(45_296L, 0L), Time32Vector::getMetaDouble)
        )
        assertEquals(
            listOf(45_296.789, 86_399.999),
            Time32Vector(al, false, MILLISECOND).metaDoubles(listOf(45_296_789L, 86_399_999L), Time32Vector::getMetaDouble)
        )

        Time32Vector(al, false, MICROSECOND).use { vec ->
            vec.writeInt(1)
            assertThrows<IllegalStateException> { vec.getMetaDouble(0) }
        }
    }

    @Test
    fun `a time64 row is its seconds of the day, and a unit coarser than micros is refused`(al: BufferAllocator) {
        assertEquals(
            listOf(45_296.789012, 0.0),
            Time64Vector(al, false, MICROSECOND).metaDoubles(listOf(45_296_789_012L, 0L), Time64Vector::getMetaDouble)
        )
        assertEquals(
            listOf(45_296.789012345, 86_399.999999999),
            Time64Vector(al, false, NANOSECOND)
                .metaDoubles(listOf(45_296_789_012_345L, 86_399_999_999_999L), Time64Vector::getMetaDouble)
        )

        Time64Vector(al, false, MILLISECOND).use { vec ->
            vec.writeLong(1)
            assertThrows<IllegalStateException> { vec.getMetaDouble(0) }
        }
    }
}
