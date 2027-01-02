package dev.nalinor.lockem.adb

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.security.Signature
import java.security.cert.X509Certificate
import java.util.Date

class AdbKeyFileTest {
    @TempDir
    lateinit var folder: File

    private fun load() = AdbKeyFile(File(folder, "adb")).load()

    @Test
    fun theKeyStaysTheSame() {
        val first = load()
        val second = load()
        assertArrayEquals(first.private.encoded, second.private.encoded)
        assertArrayEquals(first.certificate.encoded, second.certificate.encoded)
    }

    @Test
    fun theCertificateBelongsToTheKey() {
        val key = load()
        val certificate = key.certificate as X509Certificate
        certificate.verify(certificate.publicKey)
        certificate.checkValidity(Date(0))
        certificate.checkValidity()
        val text = "text".toByteArray()
        val signature =
            Signature.getInstance("SHA256withRSA").run {
                initSign(key.private)
                update(text)
                sign()
            }
        Signature.getInstance("SHA256withRSA").run {
            initVerify(certificate)
            update(text)
            check(verify(signature))
        }
    }

    @Test
    fun aDamagedFileMeansANewKey() {
        val first = load()
        val file = File(folder, "adb/key")
        val good = file.readBytes()
        for (bad in listOf(ByteArray(0), good.copyOf(good.size / 2), ByteArray(good.size) { -1 })) {
            file.writeBytes(bad)
            val second = load()
            assertFalse(first.private.encoded.contentEquals(second.private.encoded))
            assertArrayEquals(second.private.encoded, load().private.encoded)
        }
    }
}
