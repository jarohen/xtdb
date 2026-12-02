package xtdb.hash

import org.apache.arrow.memory.util.ArrowBufPointer.NULL_HASH_CODE
import org.apache.arrow.memory.util.ByteFunctionHelpers.combineHash
import xtdb.arrow.*
import xtdb.util.Hasher

/**
 * Appends `hashCode(row, hasher)` to [out] for each row of [sel] in order, or else for each row of this vector.
 * [out] must be non-nullable.
 */
fun VectorReader.hashTo(out: IntVector, hasher: Hasher, sel: IntArray? = null) = readerHashes(this, out, hasher, sel)

private fun readerHashes(rdr: VectorReader, out: IntVector, hasher: Hasher, sel: IntArray?) {
    when (rdr) {
        is Vector -> vectorHashes(rdr, out, hasher, sel)

        is IndirectVector -> readerHashes(rdr.inner, out, hasher, if (sel != null) rdr.sel.select(sel) else rdr.sel.idxs)

        else -> perRowHashes(rdr, out, sel, hasher)
    }
}

private fun vectorHashes(vec: Vector, out: IntVector, hasher: Hasher, sel: IntArray?) {
    when (vec) {
        is MonoVector -> monoHashes(vec, out, hasher, sel)
        is DenseUnionVector -> unionHashes(vec, out, hasher, sel)
        is RunEndEncodedVector -> runEndHashes(vec, out, hasher, sel)
    }
}

private fun monoHashes(vec: MonoVector, out: IntVector, hasher: Hasher, sel: IntArray?) {
    when (vec) {
        is FixedWidthVector -> fixedWidthHashes(vec, out, hasher, sel)
        is VariableWidthVector -> variableWidthHashes(vec, out, sel, hasher)

        is ExtensionVector -> when (vec) {
            is KeywordVector, is UriVector, is UuidVector, is TransitVector,
            is OidVector, is RegClassVector, is RegProcVector,
            is IntervalMonthDayMicroVector, is TsTzRangeVector -> readerHashes(vec.inner, out, hasher, sel)

            is SetVector -> setHashes(vec.inner, out, hasher, sel)
        }

        is ListVector -> listHashes(vec, out, hasher, sel)
        is MapVector -> listHashes(vec.listVector, out, hasher, sel)
        is FixedSizeListVector -> fixedSizeListHashes(vec, out, hasher, sel)
        is StructVector -> structHashes(vec, out, hasher, sel)

        is BitVector, is NullVector -> perRowHashes(vec, out, sel, hasher)
    }
}

private fun fixedWidthHashes(vec: FixedWidthVector, out: IntVector, hasher: Hasher, sel: IntArray?) {
    when (vec) {
        is NumericVector -> numericHashes(vec, out, hasher, sel)

        is DateDayVector -> out.writeHashes(vec, sel) { vec.hashCode0(it, hasher) }
        is DateMilliVector -> out.writeHashes(vec, sel) { vec.hashCode0(it, hasher) }
        is TimestampLocalVector -> out.writeHashes(vec, sel) { vec.hashCode0(it, hasher) }
        is TimestampTzVector -> out.writeHashes(vec, sel) { vec.hashCode0(it, hasher) }
        is DurationVector -> out.writeHashes(vec, sel) { vec.hashCode0(it, hasher) }

        is FixedSizeBinaryVector, is Time32Vector, is Time64Vector,
        is IntervalYearMonthVector, is IntervalDayTimeVector, is IntervalMonthDayNanoVector ->
            rawBytesHashes(vec, out, sel, hasher)
    }
}

private fun numericHashes(vec: NumericVector, out: IntVector, hasher: Hasher, sel: IntArray?) {
    when (vec) {
        is ByteVector -> out.writeHashes(vec, sel) { vec.hashCode0(it, hasher) }
        is ShortVector -> out.writeHashes(vec, sel) { vec.hashCode0(it, hasher) }
        is IntVector -> out.writeHashes(vec, sel) { vec.hashCode0(it, hasher) }
        is LongVector -> out.writeHashes(vec, sel) { vec.hashCode0(it, hasher) }
        is FloatVector -> out.writeHashes(vec, sel) { vec.hashCode0(it, hasher) }
        is DoubleVector -> out.writeHashes(vec, sel) { vec.hashCode0(it, hasher) }
        is DecimalVector -> out.writeHashes(vec, sel) { vec.hashCode0(it, hasher) }
    }
}

private fun perRowHashes(vec: VectorReader, out: IntVector, sel: IntArray?, hasher: Hasher) {
    out.writeInts(sel?.size ?: vec.valueCount) { i -> vec.hashCode(if (sel == null) i else sel[i], hasher) }
}

private inline fun IntVector.writeHashes(
    valueCount: Int, sel: IntArray?, isNull: (idx: Int) -> Boolean, hash: (idx: Int) -> Int
) = writeInts(sel?.size ?: valueCount) { i ->
    val idx = if (sel == null) i else sel[i]
    if (isNull(idx)) NULL_HASH_CODE else hash(idx)
}

private inline fun IntVector.writeHashes(
    validity: BitBuffer?, valueCount: Int, sel: IntArray?, hash: (idx: Int) -> Int
) = writeHashes(valueCount, sel, { validity != null && !validity.getBoolean(it) }, hash)

private inline fun IntVector.writeHashes(vec: FixedWidthVector, sel: IntArray?, hash: (idx: Int) -> Int) =
    writeHashes(vec.validityBuffer, vec.valueCount, sel, hash)

/**
 * For the fixed-width types that keep [FixedWidthVector]'s default `hashCode0`, which hashes each row's bytes.
 */
private fun rawBytesHashes(vec: FixedWidthVector, out: IntVector, sel: IntArray?, hasher: Hasher) {
    val data = vec.dataBuffer
    val width = vec.byteWidth
    out.writeHashes(vec.validityBuffer, vec.valueCount, sel) { data.hashCode(hasher, it * width, width) }
}

private fun variableWidthHashes(vec: VariableWidthVector, out: IntVector, sel: IntArray?, hasher: Hasher) {
    val offsets = vec.offsetBuffer
    val data = vec.dataBuffer

    out.writeHashes(vec.validityBuffer, vec.valueCount, sel) {
        val start = offsets.getInt(it)
        data.hashCode(hasher, start, offsets.getInt(it + 1) - start)
    }
}

private inline fun <R> VectorReader.withHashes(out: IntVector, hasher: Hasher, sel: IntArray?, f: (IntVector) -> R): R =
    IntVector.open(out.al, false).use { hashes ->
        readerHashes(this, hashes, hasher, sel)
        f(hashes)
    }

private inline fun IntVector.writeRangeHashes(
    els: VectorReader, hasher: Hasher, valueCount: Int, sel: IntArray?,
    isNull: (idx: Int) -> Boolean, start: (idx: Int) -> Int, count: (idx: Int) -> Int,
    combine: (acc: Int, elHash: Int) -> Int,
) {
    val rowCount = sel?.size ?: valueCount

    var elCount = 0
    for (i in 0 until rowCount) {
        val idx = if (sel == null) i else sel[i]
        if (!isNull(idx)) elCount += count(idx)
    }

    val elSel = IntArray(elCount)
    var elPos = 0
    for (i in 0 until rowCount) {
        val idx = if (sel == null) i else sel[i]
        if (!isNull(idx)) {
            val elStart = start(idx)
            repeat(count(idx)) { elSel[elPos++] = elStart + it }
        }
    }

    els.withHashes(this, hasher, elSel) { elHashes ->
        var elHashIdx = 0
        writeHashes(valueCount, sel, isNull) { idx ->
            var hash = 0
            repeat(count(idx)) { hash = combine(hash, elHashes.getInt(elHashIdx++)) }
            hash
        }
    }
}

private fun listHashes(vec: ListVector, out: IntVector, hasher: Hasher, sel: IntArray?) =
    out.writeRangeHashes(
        vec.listElements, hasher, vec.valueCount, sel,
        vec::isNull, vec::getListStartIndex, vec::getListCount, ::combineHash
    )

private fun fixedSizeListHashes(vec: FixedSizeListVector, out: IntVector, hasher: Hasher, sel: IntArray?) =
    out.writeRangeHashes(
        vec.listElements, hasher, vec.valueCount, sel,
        vec::isNull, vec::getListStartIndex, vec::getListCount, ::combineHash
    )

private fun setHashes(vec: ListVector, out: IntVector, hasher: Hasher, sel: IntArray?) =
    out.writeRangeHashes(
        vec.listElements, hasher, vec.valueCount, sel,
        vec::isNull, vec::getListStartIndex, vec::getListCount, Int::plus
    )

private fun structHashes(vec: StructVector, out: IntVector, hasher: Hasher, sel: IntArray?) {
    val rowCount = sel?.size ?: vec.valueCount
    val rows = IntArray(rowCount)
    var nonNullCount = 0
    for (i in 0 until rowCount) {
        val idx = if (sel == null) i else sel[i]
        if (!vec.isNull(idx)) rows[nonNullCount++] = idx
    }

    val nonNullRows = rows.copyOf(nonNullCount)
    val rowHashes = IntArray(nonNullCount)

    for (child in vec.children.values) {
        child.withHashes(out, hasher, nonNullRows) { childHashes ->
            for (k in 0 until nonNullCount) rowHashes[k] = combineHash(rowHashes[k], childHashes.getInt(k))
        }
    }

    var k = 0
    out.writeHashes(vec.valueCount, sel, vec::isNull) { rowHashes[k++] }
}

private fun unionHashes(vec: DenseUnionVector, out: IntVector, hasher: Hasher, sel: IntArray?) {
    val rowCount = sel?.size ?: vec.valueCount
    val legCount = vec.vectors.count()

    val legStarts = IntArray(legCount + 1)
    for (i in 0 until rowCount) {
        val idx = if (sel == null) i else sel[i]
        val typeId = vec.getTypeId(idx).toInt()
        check(typeId >= 0) { "union row $idx has no leg to hash" }
        legStarts[typeId + 1]++
    }
    for (typeId in 0 until legCount) legStarts[typeId + 1] += legStarts[typeId]

    val legOffsets = IntArray(rowCount)
    val positions = IntArray(rowCount)
    val nextPos = legStarts.copyOf(legCount)
    for (i in 0 until rowCount) {
        val idx = if (sel == null) i else sel[i]
        val pos = nextPos[vec.getTypeId(idx).toInt()]++
        legOffsets[pos] = vec.getLegOffset(idx)
        positions[pos] = i
    }

    val hashes = IntArray(rowCount)
    for (typeId in 0 until legCount) {
        val from = legStarts[typeId]
        val to = legStarts[typeId + 1]
        if (from == to) continue

        vec.legAt(typeId).withHashes(out, hasher, legOffsets.copyOfRange(from, to)) { legHashes ->
            for (pos in from until to) hashes[positions[pos]] = legHashes.getInt(pos - from)
        }
    }

    out.writeInts(rowCount) { hashes[it] }
}

private fun runEndHashes(vec: RunEndEncodedVector, out: IntVector, hasher: Hasher, sel: IntArray?) =
    vec.valuesVector.withHashes(out, hasher, null) { runHashes ->
        out.writeInts(sel?.size ?: vec.valueCount) { i -> runHashes.getInt(vec.runIdx(if (sel == null) i else sel[i])) }
    }
