package xtdb.trie

import org.apache.arrow.memory.util.ArrowBufPointer
import xtdb.api.error.Fault
import xtdb.arrow.LongLongVectorReader
import xtdb.arrow.RelationReader
import java.lang.Long.compareUnsigned

/**
 * The event columns of one page, shared by every [EventRowPointer] over it.
 */
class EventColumns(relReader: RelationReader) {
    internal val rowCount = relReader.rowCount
    internal val iidReader = relReader["_iid"] as LongLongVectorReader

    internal val sysFromReader = relReader["_system_from"]
    internal val validFromReader = relReader["_valid_from"]
    internal val validToReader = relReader["_valid_to"]

    internal val opReader = relReader["op"]

    // type ids differ between pages: `put` is 0 in one and 2 in another
    internal val opsByTypeId = opReader.legNames!!.map(EventOp::ofLegOrNull).toTypedArray()
}

class EventRowPointer(columns: EventColumns, path: ByteArray) {
    constructor(relReader: RelationReader, path: ByteArray) : this(EventColumns(relReader), path)

    private val rowCount = columns.rowCount
    private val iidReader = columns.iidReader
    private val sysFromReader = columns.sysFromReader
    private val validFromReader = columns.validFromReader
    private val validToReader = columns.validToReader
    private val opReader = columns.opReader
    private val opsByTypeId = columns.opsByTypeId

    var iidHigh: Long = -1
        private set

    var iidLow: Long = -1
        private set

    var systemFrom: Long = -1
        private set

    private fun indexOf(path: ByteArray): Int {
        var left = 0
        var right = rowCount
        var mid: Int
        val probe = ArrowBufPointer()
        while (left < right) {
            mid = (left + right) / 2
            if (Bucketer.DEFAULT.compareToPath(iidReader.getPointer(mid, probe), path) < 0) left = mid + 1
            else right = mid
        }

        return left
    }

    private var iidRunEnd = 0

    var index: Int = -1
        private set(value) {
            field = value
            if (value < rowCount) {
                if (value >= iidRunEnd) {
                    iidHigh = iidReader.getLongLongHigh(value)
                    iidLow = iidReader.getLongLongLow(value)
                    iidRunEnd = iidReader.storedRunEnd(value)
                }
                systemFrom = sysFromReader.getLong(value)
            }
        }

    init {
        // done separately s.t. the setter is called
        index = indexOf(path)
    }

    val maxIndex: Int = Bucketer.DEFAULT.incrementPath(path)?.let { indexOf(it) } ?: rowCount

    fun nextIndex() = ++index

    fun skipToNextIid() {
        index = iidReader.equalRunEnd(index, maxIndex)
    }

    fun getIidPointer(reuse: ArrowBufPointer) = iidReader.getPointer(index, reuse)

    val validFrom get() = validFromReader.getLong(index)
    val validTo get() = validToReader.getLong(index)
    val op: EventOp
        get() = opsByTypeId[opReader.getTypeId(index).toInt()]
            ?: opReader.getLeg(index).let { leg ->
                throw Fault("unknown op leg: $leg", "xtdb/unknown-op-leg", mapOf("leg" to leg))
            }

    fun isValid(): Boolean = index < maxIndex

    fun sameIidAs(iidHigh: Long, iidLow: Long) = this.iidHigh == iidHigh && this.iidLow == iidLow

    companion object {
        /** Orders events by iid ascending (unsigned), then newest system-time first. */
        @JvmStatic
        fun compare(l: EventRowPointer, r: EventRowPointer): Int {
            if (l.iidHigh != r.iidHigh) return compareUnsigned(l.iidHigh, r.iidHigh)
            if (l.iidLow != r.iidLow) return compareUnsigned(l.iidLow, r.iidLow)
            return r.systemFrom.compareTo(l.systemFrom)
        }
    }
}
