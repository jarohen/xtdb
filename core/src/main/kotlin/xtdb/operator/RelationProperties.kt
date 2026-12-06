package xtdb.operator

import clojure.lang.Symbol
import xtdb.api.DatabaseName
import xtdb.api.TableRef
import xtdb.util.asIidOrNull

/**
 * How a base column's values determine the IID of the entity their row belongs to.
 */
sealed interface IidDerivation {

    /**
     * The IID of the entity that a row holding [value] in this column belongs to,
     * or null if [value] isn't of a type that can hold one.
     */
    fun iidOf(value: Any): ByteArray?

    /** The column holds the entity's `_id`. */
    data object Id : IidDerivation {
        override fun iidOf(value: Any): ByteArray? = value.asIidOrNull
    }

    /** The column holds the entity's IID itself. */
    data object Iid : IidDerivation {
        override fun iidOf(value: Any): ByteArray? = value as? ByteArray
    }
}

/**
 * The base-table column an emitted column passes through from: every non-null value of the emitted column is a value of this one.
 */
data class ColumnSource(val dbName: DatabaseName, val table: TableRef, val column: String) {
    val iidDerivation: IidDerivation?
        get() = when (column) {
            "_id" -> IidDerivation.Id
            "_iid" -> IidDerivation.Iid
            else -> null
        }
}

/**
 * What an emitted relation declares about its columns beyond their types: for each column that passes through from a base-table column, which one.
 *
 * A column without a source makes no claim.
 * Sources originate at a scan.
 *
 * A join may restrict the scan behind a sourced column to the rows its build side can match, below every operator in between.
 * So an operator keeps a column's source only where filtering its input on that column's values, then applying it, gives the same rows with those values as applying it unfiltered:
 * a window only for its partition columns, a sort not at all once it has a limit or offset,
 * and a `let` not at all, as the filter would reach its bound relation, which every reference to it reads.
 */
class RelationProperties private constructor(private val provenance: Map<Symbol, ColumnSource>) {

    fun iidDerivation(col: Symbol): IidDerivation? = provenance[col]?.iidDerivation

    /**
     * The properties of a relation whose every column in [outToIn] is a copy of the input column it maps to.
     */
    fun project(outToIn: Map<Symbol, Symbol>): RelationProperties =
        RelationProperties(outToIn.mapNotNull { (out, inCol) -> provenance[inCol]?.let { out to it } }.toMap())

    fun restrictTo(cols: Collection<Symbol>): RelationProperties =
        RelationProperties(provenance.filterKeys { it in cols })

    /**
     * The properties of this relation's and [other]'s columns side by side, rows repeated or null-extended.
     * A column both sides carry keeps a source only where both sides agree on it.
     */
    fun crossedWith(other: RelationProperties): RelationProperties =
        RelationProperties(
            (provenance + other.provenance)
                .filter { (col, src) -> provenance[col].let { it == null || it == src } }
        )

    companion object {
        @JvmField
        val NONE = RelationProperties(emptyMap())

        @JvmStatic
        fun ofScan(dbName: DatabaseName, table: TableRef, cols: Collection<Symbol>) =
            RelationProperties(cols.associateWith { ColumnSource(dbName, table, it.name) })
    }
}
