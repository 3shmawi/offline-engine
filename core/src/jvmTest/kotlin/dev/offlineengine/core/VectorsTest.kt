package dev.offlineengine.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.fail

/** The JSON files in spec/vectors: the contract every implementation must meet (wire protocol §0). */
class VectorsTest {
    private fun load(name: String): JsonObject =
        Json.parseToJsonElement(File(System.getProperty("vectors.dir"), name).readText()).jsonObject

    private val keysDoc = load("keys.json")
    private val keys = RoomKeys(
        hex(keysDoc.str("roomId")), hex(keysDoc.str("roomKey")), JvmCrypto,
    )
    private val codec = FrameCodec(keys, JvmCrypto)

    private fun JsonObject.str(k: String) = getValue(k).jsonPrimitive.content

    @Test
    fun keySchedule() {
        assertEquals(keysDoc.str("roomTag").toLong(16), keys.roomTag)
        assertEquals(keysDoc.str("joinKey"), keys.joinKey.hex())
        for (s in keysDoc.getValue("senderKeys").jsonArray.map { it.jsonObject }) {
            assertEquals(s.str("key"), keys.senderKey(s.getValue("member").jsonPrimitive.int, s.getValue("epoch").jsonPrimitive.int).hex())
        }
        for (n in keysDoc.getValue("nonces").jsonArray.map { it.jsonObject }) {
            val got = FrameCodec.nonce(n.getValue("epoch").jsonPrimitive.int, n.getValue("sender").jsonPrimitive.int, n.getValue("seq").jsonPrimitive.long)
            assertEquals(n.str("nonce"), got.hex())
        }
    }

    @Test
    fun validFramesSealToTheExactBytesAndOpen() {
        val doc = load("frames.json")
        assertEquals(doc.getValue("overhead").jsonPrimitive.int, FrameCodec.OVERHEAD)
        for (v in doc.getValue("valid").jsonArray.map { it.jsonObject }) {
            val name = v.str("name")
            val useJoin = v.getValue("useJoinKey").jsonPrimitive.boolean
            val frame = Frame(
                flags = v.getValue("flags").jsonPrimitive.int,
                roomTag = keys.roomTag,
                sender = v.getValue("sender").jsonPrimitive.int,
                epoch = v.getValue("epoch").jsonPrimitive.int,
                channel = v.getValue("channel").jsonPrimitive.int,
                seq = v.getValue("seq").jsonPrimitive.long,
                payload = hex(v.str("payload")),
            )
            assertContentEquals(hex(v.str("frame")), codec.seal(frame, useJoin), name)
            val opened = codec.open(hex(v.str("frame")), useJoin)
            assertIs<Opened.Ok>(opened, name)
            assertEquals(frame, opened.frame, name)
        }
    }

    @Test
    fun invalidFramesAreDropped() {
        for (v in load("frames.json").getValue("invalid").jsonArray.map { it.jsonObject }) {
            val r = codec.open(hex(v.str("frame")), v.getValue("useJoinKey").jsonPrimitive.boolean)
            if (r !is Opened.Dropped) fail("accepted ${v.str("name")}")
        }
    }

    @Test
    fun replayWindowSteps() {
        val w = ReplayWindow()
        for (step in load("replay_window.json").getValue("steps").jsonArray.map { it.jsonObject }) {
            val seq = step.getValue("seq").jsonPrimitive.long
            val want = ReplayWindow.Result.valueOf(step.getValue("result").jsonPrimitive.content.uppercase())
            assertEquals(want, w.checkAndUpdate(seq), "seq $seq")
        }
    }
}
