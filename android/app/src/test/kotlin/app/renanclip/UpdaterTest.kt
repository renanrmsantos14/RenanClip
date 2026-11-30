package app.renanclip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdaterTest {
    @Test fun versaoNova() {
        assertTrue(Updater.newer("0.0.7", "v0.0.8"))
        assertTrue(Updater.newer("0.0.9", "v0.0.10")) // numérico, não texto
        assertTrue(Updater.newer("0.9.9", "v1.0.0"))
        assertFalse(Updater.newer("0.0.8", "v0.0.8"))
        assertFalse(Updater.newer("0.0.10", "v0.0.9"))
        assertFalse(Updater.newer("0.0.7", "v0.0.8-beta"))
        assertFalse(Updater.newer("0.0.7", "lixo"))
    }

    @Test fun hashDoApk() {
        val h = "a".repeat(64); val o = "b".repeat(64)
        val sums = "$o  renanclip-linux-x86_64\n${h.uppercase()} *renanclip-android.apk\n"
        assertEquals(h, Updater.sumFor(sums, "renanclip-android.apk"))
        assertNull(Updater.sumFor(sums, "outro.apk"))
        assertNull(Updater.sumFor("curto  renanclip-android.apk", "renanclip-android.apk"))
    }
}
