package dev.offlineengine.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.fail

/** spec/vectors/control.json: decode every message to its fields and re-encode to the same bytes. */
class ControlVectorsTest {
    private val doc = Json.parseToJsonElement(File(System.getProperty("vectors.dir"), "control.json").readText()).jsonObject

    private val JsonElement.o get() = jsonObject
    private fun JsonObject.s(k: String) = getValue(k).jsonPrimitive.content
    private fun JsonObject.i(k: String) = getValue(k).jsonPrimitive.int
    private fun JsonObject.l(k: String) = getValue(k).jsonPrimitive.long

    private fun roster(o: JsonObject) = Roster(
        o.getValue("members").jsonArray.map {
            val m = it.o
            Member(m.i("memberId"), Platform.of(m.i("platform")), m.getValue("isHost").jsonPrimitive.boolean, m.s("name"), m.i("nextRelSeq"))
        },
        o.getValue("successors").jsonArray.map { it.jsonPrimitive.int },
    )

    private fun expected(name: String, f: JsonObject): Control = when (name) {
        "join_req", "join_req_rejoin", "join_req_host_offer" -> Control.JoinReq(
            hex(f.s("nonce")), f.s("name"), Platform.of(f.i("platform")), f.i("capabilities"),
            if (f.containsKey("previousMemberId")) f.i("previousMemberId") else null,
            if (f.containsKey("hostMembers")) f.i("hostMembers") else null,
        )
        "join_ack" -> Control.JoinAck(hex(f.s("nonce")), f.i("memberId"), f.i("hostId"), f.l("hostMicros"), roster(f.getValue("roster").o))
        "join_reject" -> Control.JoinReject(hex(f.s("nonce")), f.i("reason"))
        "roster" -> Control.RosterUpdate(f.l("rosterVersion"), roster(f.getValue("roster").o))
        "leave" -> Control.Leave(f.i("memberId"), f.i("reason"))
        "ping" -> Control.Ping(f.l("pingId"), f.l("micros"))
        "pong" -> Control.Pong(f.l("pingId"), f.l("micros"))
        "ack" -> Control.Ack(f.getValue("entries").jsonArray.map { AckEntry(it.o.i("sender"), it.o.l("seq")) })
        "host_handover" -> Control.HostHandover(f.i("newHostId"), f.l("rosterVersion"))
        "rel_skip" -> Control.RelSkip(f.i("sender"), f.getValue("ranges").jsonArray.map { SkipRange(it.o.i("first"), it.o.i("count")) })
        else -> fail("unknown vector $name")
    }

    @Test
    fun everyMessageEncodesToTheVectorBytesAndDecodesBack() {
        for (m in doc.getValue("messages").jsonArray.map { it.o }) {
            val name = m.s("name")
            val want = expected(name, m.getValue("fields").o)
            assertEquals(m.s("hex"), Control.encode(want).hex(), name)
            val got = Control.decode(hex(m.s("hex")))
            assertEquals(Control.encode(want).hex(), Control.encode(got!!).hex(), "$name round trip")
        }
    }

    @Test
    fun malformedPayloadsThrow() {
        for (m in doc.getValue("malformed").jsonArray.map { it.o }) {
            try {
                Control.decode(hex(m.s("hex")))
                fail("accepted ${m.s("name")}")
            } catch (expected: MalformedException) {
            }
        }
    }

    @Test
    fun unknownTypeIsIgnored() {
        assertNull(Control.decode(hex(doc.getValue("unknownType").o.s("hex"))))
    }

    @Test
    fun invalidUtf8IsMalformed() {
        val bad = byteArrayOf(Control.JOIN_REQ.toByte()) + ByteArray(16) + byteArrayOf(2, 0xC3.toByte(), 0x28) + byteArrayOf(1, 0, 0)
        val e = runCatching { Control.decode(bad) }.exceptionOrNull()
        assertIs<MalformedException>(e)
    }
}
