package io.github.romanvht.byedpi

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.romanvht.byedpi.utility.SecretStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Needs a device or emulator: the key lives in the real Android Keystore. Run with `./gradlew connectedDebugAndroidTest`. */
@RunWith(AndroidJUnit4::class)
class SecretStoreTest {
    @Test
    fun roundTrip() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
        val stored = SecretStore.encrypt("pa ss:wörd")
        assertTrue(SecretStore.isEncrypted(stored))
        assertFalse(stored.contains("wörd"))
        assertEquals("pa ss:wörd", SecretStore.decrypt(stored))
    }

    @Test
    fun sameSecretEncryptsDifferentlyEachTime() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
        assertNotEquals(SecretStore.encrypt("secret"), SecretStore.encrypt("secret"))
    }

    @Test
    fun tamperedOrForeignDataIsRejected() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
        val stored = SecretStore.encrypt("secret")
        val broken = stored.dropLast(6) + (if (stored.takeLast(6) == "AAAAAA") "BBBBBB" else "AAAAAA")
        assertNull(SecretStore.decrypt(broken))
        assertNull(SecretStore.decrypt("enc:v1:AAAA"))
    }

    @Test
    fun plainTextFromOlderVersionsPassesThroughAndEmptyStaysEmpty() {
        assertEquals("old-password", SecretStore.decrypt("old-password"))
        assertEquals("", SecretStore.encrypt(""))
    }
}
