@file:JvmName("Iid")
package xtdb.util

import clojure.lang.Keyword
import xtdb.asBytes
import xtdb.api.error.Incorrect
import java.security.MessageDigest
import java.util.UUID

private val messageDigest = ThreadLocal.withInitial { MessageDigest.getInstance("SHA-256") }

/**
 * The IID of the entity with this `_id`, or null if this isn't of a type an `_id` can hold.
 */
val Any?.asIidOrNull: ByteArray?
    get() = when (this) {
        is UUID -> this.asBytes
        else -> {
            val eidBytes = when (this) {
                is String -> "s$this".toByteArray()
                is Keyword -> "k$this".toByteArray()
                is Int, is Long, is Short, is Byte -> "i$this".toByteArray()
                else -> return null
            }
            messageDigest.get().digest(eidBytes).copyOfRange(0, 16)
        }
    }

val Any?.asIid: ByteArray
    get() = asIidOrNull ?: throw Incorrect(
        "Invalid ID type: ${this?.javaClass?.name}",
        "xtdb/invalid-id",
        mapOf("type" to this?.javaClass?.name, "eid" to this)
    )
