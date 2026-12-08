package dev.caraalink.link

import android.view.MotionEvent
import dev.caraalink.diagnostics.DiagnosticLogger
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Head unit's CONFIG_CAPTURE request (layout in claude/roadmap.md). */
data class CaptureConfig(
    val width: Int,
    val height: Int,
    val wantFps: Int,
    val wantEncoder: Int,
    val bitRate: Int,
    val orientation: Int,
    val displayId: Int,
    val supportExtendProtocol: Int,
    /** CarbitLink sizes go down to a multiple of 16. QDLink only rounds to even. */
    val align: Int = 16,
) {
    val encodeWidth get() = width and (align - 1).inv()
    val encodeHeight get() = height and (align - 1).inv()

    companion object {
        fun parse(b: ByteArray): CaptureConfig {
            val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
            val w = bb.short.toInt() and 0xFFFF
            val h = bb.short.toInt() and 0xFFFF
            val fps = bb.int
            val enc = bb.int.let { if (it == 0) 1 else it }
            bb.int // supportCodec
            bb.short; bb.short // min/max quality
            val bitRate = bb.int
            var orientation = 0
            var displayId = 0
            var ext = 0
            if (bb.remaining() >= 8) {
                bb.get(); bb.get() // capScreenMode, touchMode
                orientation = bb.get().toInt()
                displayId = bb.get().toInt()
                bb.get() // videoType
                ext = bb.get().toInt()
            }
            return CaptureConfig(w, h, fps, enc, bitRate, orientation, displayId, ext)
        }
    }
}

/**
 * What a mirror channel needs from an ADB stream -- just enough to be
 * implemented by a fake in a pure-JVM test, instead of requiring a real
 * [AdbTransport] (and the USB accessory under it). [AdbTransport.Stream] is
 * the real, production implementation; `FakeStream` in the test sources is
 * the headless one (see MirrorChannelsTest.kt).
 */
interface MirrorStream {
    val localId: Int
    val closed: Boolean
    fun write(data: ByteArray)
    /** How long the oldest queued write has waited; 0 when nothing is queued. */
    fun backlogAgeMs(): Long
    fun clearBacklog()
}

/** A write waiting in a transport queue, stamped so [MirrorStream.backlogAgeMs] can tell how stale the link is. */
class Queued(val bytes: ByteArray, val video: Boolean = true) {
    private val at = System.nanoTime()
    fun ageMs() = (System.nanoTime() - at) / 1_000_000
}

/** Callbacks from the mirror channels into [CarSession]. */
interface MirrorHost {
    fun onCaptureConfig(config: CaptureConfig)
    fun onStartVideo(): Boolean
    fun onTouch(action: Int, x: Int, y: Int)
    /** Every finger down, for pinch zoom: [action] is Android's, pointer index included. */
    fun onTouchPointers(action: Int, ids: IntArray, xs: FloatArray, ys: FloatArray) {
        if (ids.size == 1) onTouch(action, xs[0].toInt(), ys[0].toInt())
    }
    fun onKey(key: Int)
    fun onDataStreamOpen(stream: MirrorStream)
    fun onDataStreamClosed(stream: MirrorStream)
    fun onFrameRequested(stream: MirrorStream)
}

private fun req(type: Int, body: ByteArray?): ByteArray {
    val len = body?.size ?: 0
    return ByteBuffer.allocate(8 + len).order(ByteOrder.LITTLE_ENDIAN)
        .putShort(type.toShort()).putShort(len.toShort()).putInt(0)
        .apply { if (body != null) put(body) }.array()
}

/** Splits a byte stream into 8-byte-head (`short type, short len, int token`) messages. */
private class ReqFramer {
    private var buf = ByteArray(0)
    fun feed(data: ByteArray, onMessage: (type: Int, body: ByteArray) -> Unit) {
        buf += data
        while (buf.size >= 8) {
            val bb = ByteBuffer.wrap(buf, 0, 8).order(ByteOrder.LITTLE_ENDIAN)
            val type = bb.getShort(0).toInt() and 0xFFFF
            val len = bb.getShort(2).toInt() and 0xFFFF
            if (buf.size < 8 + len) return
            val body = buf.copyOfRange(8, 8 + len)
            buf = buf.copyOfRange(8 + len, buf.size)
            onMessage(type, body)
        }
    }
}

/** Mirror control channel, tcp:10921. */
class MirrorControlChannel(
    private val logger: DiagnosticLogger,
    private val host: MirrorHost,
    private val context: android.content.Context? = null,
) : AdbTransport.StreamHandler {

    private val framers = HashMap<Int, ReqFramer>()
    private val fingers = Fingers(logger, host)

    override fun onOpen(stream: MirrorStream) {
        framers[stream.localId] = ReqFramer()
    }

    override fun onClose(stream: MirrorStream) {
        framers.remove(stream.localId)
    }

    override fun onData(stream: MirrorStream, data: ByteArray) {
        val framer = framers.getOrPut(stream.localId) { ReqFramer() }
        framer.feed(data) { type, body -> handle(stream, type, body) }
    }

    private fun handle(stream: MirrorStream, type: Int, body: ByteArray) {
        // Protocol sniffer (Settings > Debug > "Verbose protocol logging"):
        // normally heartbeat/screen-event are too frequent to log, but when
        // the sniffer is on, log every message with a hex preview.
        val sniffing = context != null && dev.caraalink.settings.AppSettings.verboseLogging(context)
        if (type != REQ_SCREEN_EVENT && type != REQ_HEARTBEAT) {
            logger.log("MIRROR ctrl 0x%04X len=%d".format(type, body.size) + if (sniffing) " " + dev.caraalink.diagnostics.ProtocolSniffer.hexPreview(body) else "")
        } else if (sniffing) {
            logger.log("MIRROR ctrl 0x%04X len=%d [sniff] ".format(type, body.size) + dev.caraalink.diagnostics.ProtocolSniffer.hexPreview(body))
        }
        when (type) {
            REQ_GET_VERSION -> stream.write(req(0x31, ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(5002).putInt(1).array()))
            REQ_HEARTBEAT -> stream.write(req(0x41, null))
            REQ_CONFIG_CAPTURE -> {
                val cfg = CaptureConfig.parse(body)
                logger.log("CONFIG_CAPTURE $cfg")
                host.onCaptureConfig(cfg)
                val rly = ByteBuffer.allocate(if (cfg.supportExtendProtocol != 0) 9 else 8).order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(H264).putShort(cfg.encodeWidth.toShort()).putShort(cfg.encodeHeight.toShort())
                if (cfg.supportExtendProtocol != 0) rly.put(cfg.supportExtendProtocol.toByte())
                stream.write(req(0x11, rly.array()))
            }
            REQ_DATA_START -> stream.write(req(if (host.onStartVideo()) 0x71 else RLY_INIT_FAILED, null))
            REQ_SCREEN_EVENT -> {
                if (body.size < 10) return
                val bb = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN)
                val evType = bb.short.toInt()
                val x = bb.short.toInt()
                val y = bb.short.toInt()
                val slot = bb.short.toInt()
                val key = bb.short.toInt() and 0xFFFF
                when (evType) {
                    1, 2, 3 -> fingers.event(evType, slot, x, y)
                    4 -> host.onKey(key)
                }
            }
            else -> stream.write(req(RLY_UN_SUPPORT, null))
        }
    }

    companion object {
        const val REQ_CONFIG_CAPTURE = 0x10
        const val REQ_SCREEN_EVENT = 0x20
        const val REQ_GET_VERSION = 0x30
        const val REQ_HEARTBEAT = 0x40
        const val REQ_DATA_START = 0x70
        const val RLY_UN_SUPPORT = 0x7F02
        const val RLY_INIT_FAILED = 0x7F05
        const val H264 = 2
        const val KEY_HOME = 1042
        const val KEY_BACK = 1044
    }
}

/** Mirror data channel, tcp:10920: the car pulls (0x72) or we push H.264 frames. */
class MirrorDataChannel(
    private val logger: DiagnosticLogger,
    private val host: MirrorHost,
) : AdbTransport.StreamHandler {

    private val framers = HashMap<Int, ReqFramer>()

    override fun onOpen(stream: MirrorStream) {
        framers[stream.localId] = ReqFramer()
        logger.log("MIRROR data stream open (local ${stream.localId})")
        host.onDataStreamOpen(stream)
    }

    override fun onClose(stream: MirrorStream) {
        framers.remove(stream.localId)
        host.onDataStreamClosed(stream)
    }

    override fun onData(stream: MirrorStream, data: ByteArray) {
        framers.getOrPut(stream.localId) { ReqFramer() }.feed(data) { type, _ ->
            if (type == REQ_DATA_NEXT) host.onFrameRequested(stream) else stream.write(req(0x7F02, null))
        }
    }

    companion object {
        const val REQ_DATA_NEXT = 0x72

        /** One frame on the wire: int32 LE length + Annex-B bytes (non-movie mode). */
        fun frame(data: ByteArray): ByteArray =
            ByteBuffer.allocate(4 + data.size).order(ByteOrder.LITTLE_ENDIAN).putInt(data.size).put(data).array()

        val NO_FRAME = ByteArray(4)
    }
}

/**
 * The car's screen events say which finger ("slot") each one is. Read as one finger, a pinch made the touch
 * jump between both fingers: Google Maps took it for a wild drag, the map flew off and stopped following the
 * car. Here every finger down is tracked and each event goes out with all of them, as Android expects.
 * A car that always says slot 0 gets exactly what it got before.
 */
internal class Fingers(private val logger: DiagnosticLogger, private val host: MirrorHost) {
    /** Fingers down, in the order they went down: slot to position. */
    private val down = LinkedHashMap<Int, Pair<Float, Float>>()
    private var slotsLogged = 0

    /** [type]: 1 up, 2 down, 3 move, as the car sends them. */
    fun event(type: Int, rawSlot: Int, x: Int, y: Int) {
        // Anything odd is the first finger: never more pointers than a hand has.
        val slot = rawSlot.takeIf { it in 0 until MAX_FINGERS } ?: 0
        if (slot != 0 && slotsLogged++ < SLOTS_LOGGED) logger.log("touch: finger $slot (type $type)")
        val pos = x.toFloat() to y.toFloat()
        when (type) {
            2, 3 -> {
                val isNew = slot !in down
                down[slot] = pos
                // A down for a finger already down (a car that only ever says slot 0) is a move, as before.
                send(
                    when {
                        !isNew -> MotionEvent.ACTION_MOVE
                        down.size == 1 -> MotionEvent.ACTION_DOWN
                        else -> pointer(MotionEvent.ACTION_POINTER_DOWN, slot)
                    },
                )
            }
            1 -> {
                if (down.isEmpty()) {
                    host.onTouch(MotionEvent.ACTION_UP, x, y)
                    return
                }
                if (slot in down) down[slot] = pos
                if (down.size == 1 || slot !in down) {
                    send(MotionEvent.ACTION_UP)
                    down.clear()
                } else {
                    send(pointer(MotionEvent.ACTION_POINTER_UP, slot))
                    down.remove(slot)
                }
            }
        }
    }

    private fun pointer(action: Int, slot: Int): Int =
        action or (down.keys.indexOf(slot).coerceAtLeast(0) shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)

    private fun send(action: Int) {
        val slots = down.keys.toIntArray()
        if (slots.isEmpty()) return
        val xs = FloatArray(slots.size) { down.getValue(slots[it]).first }
        val ys = FloatArray(slots.size) { down.getValue(slots[it]).second }
        host.onTouchPointers(action, slots, xs, ys)
    }

    companion object {
        const val MAX_FINGERS = 10
        const val SLOTS_LOGGED = 20
    }
}
