package dev.caraalink.link

import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QdTouchTest {
    /** The car's touch message: action int, finger count, then id, action, x, y for each finger. */
    private fun touch(action: Int, vararg fingers: Triple<Int, Float, Float>): ByteArray {
        val bb = ByteBuffer.allocate(5 + 10 * fingers.size)
        bb.putInt(action).put(fingers.size.toByte())
        for ((id, x, y) in fingers) bb.put(id.toByte()).put(3).putFloat(x).putFloat(y)
        return bb.array()
    }

    @Test
    fun secondFingerDownReadsBothFingers() {
        val (ids, xs, ys) = QdTransport.fingers(touch(261, Triple(0, 302.75f, 29.9f), Triple(1, 500f, 400f)))!!
        assertArrayEquals(intArrayOf(0, 1), ids)
        assertArrayEquals(floatArrayOf(302.75f, 500f), xs, 0f)
        assertArrayEquals(floatArrayOf(29.9f, 400f), ys, 0f)
    }

    @Test
    fun oneFingerOrMissingRecordIsNotAPinch() {
        assertNull(QdTransport.fingers(touch(2, Triple(0, 1f, 2f))))
        val cut = touch(2, Triple(0, 1f, 2f), Triple(1, 3f, 4f)).copyOf(15)
        assertNull(QdTransport.fingers(cut))
    }

    @Test
    fun moveKeepsAndroidAction() {
        val p = touch(2, Triple(0, 1f, 2f), Triple(1, 3f, 4f))
        assertEquals(2, QdTransport.fingers(p)!!.first.size)
    }
}
