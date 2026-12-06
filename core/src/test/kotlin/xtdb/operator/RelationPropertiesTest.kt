package xtdb.operator

import clojure.lang.Keyword
import clojure.lang.Symbol
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import xtdb.api.TableRef
import xtdb.util.asIid
import java.util.UUID

class RelationPropertiesTest {
    private fun sym(s: String) = Symbol.intern(s)

    private val orders = TableRef(tableName = "orders")
    private val scan = RelationProperties.ofScan("xtdb", orders, listOf(sym("_id"), sym("_iid"), sym("v")))

    @Test
    fun `a scan derives IIDs from its _id and _iid columns only`() {
        assertEquals(IidDerivation.Id, scan.iidDerivation(sym("_id")))
        assertEquals(IidDerivation.Iid, scan.iidDerivation(sym("_iid")))
        assertNull(scan.iidDerivation(sym("v")))
        assertNull(RelationProperties.NONE.iidDerivation(sym("_id")))
    }

    @Test
    fun `projection carries a source to every copy of its column, and to nothing else`() {
        val p = scan.project(mapOf(sym("a") to sym("_id"), sym("b") to sym("_id"), sym("c") to sym("v")))
        assertEquals(IidDerivation.Id, p.iidDerivation(sym("a")))
        assertEquals(IidDerivation.Id, p.iidDerivation(sym("b")))
        assertNull(p.iidDerivation(sym("_id")))
    }

    @Test
    fun `restricting drops the columns left out`() {
        val p = scan.restrictTo(listOf(sym("v")))
        assertNull(p.iidDerivation(sym("_id")))
    }

    @Test
    fun `crossing keeps both sides' sources, and drops a column whose sides disagree`() {
        val other = RelationProperties.ofScan("xtdb", TableRef(tableName = "customers"), listOf(sym("_id"), sym("c")))
            .project(mapOf(sym("_id") to sym("c"), sym("cid") to sym("_id")))

        val p = scan.crossedWith(other)
        assertEquals(IidDerivation.Iid, p.iidDerivation(sym("_iid")))
        assertEquals(IidDerivation.Id, p.iidDerivation(sym("cid")))
        assertNull(p.iidDerivation(sym("_id")))

        assertEquals(IidDerivation.Id, scan.crossedWith(scan).iidDerivation(sym("_id")))
    }

    @Test
    fun `an _id derivation maps every valid id type to its IID, and other values to none`() {
        val uuid = UUID.randomUUID()
        val kw = Keyword.intern("foo")
        for (v in listOf<Any>(uuid, "foo", kw, 5L, 5, 5.toShort(), 5.toByte()))
            assertArrayEquals(v.asIid, IidDerivation.Id.iidOf(v), "$v")

        assertArrayEquals(5L.asIid, IidDerivation.Id.iidOf(5))
        assertNull(IidDerivation.Id.iidOf(5.0))
    }

    @Test
    fun `an _iid derivation passes IID bytes through`() {
        val iid = UUID.randomUUID().asIid
        assertSame(iid, IidDerivation.Iid.iidOf(iid))
        assertNull(IidDerivation.Iid.iidOf("not bytes"))
    }
}
