package dev.nalinor.lockem.adb

import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.DERBitString
import org.bouncycastle.asn1.DERNull
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.asn1.x509.Time
import org.bouncycastle.asn1.x509.V3TBSCertificateGenerator
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.math.BigInteger
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date

/** What Android remembers after pairing, and the certificate that TLS wants around it. */
internal class AdbKey(
    val private: PrivateKey,
    val certificate: Certificate,
)

/** Both parts are in one file, so that a crash never leaves a key with somebody else's certificate. */
internal class AdbKeyFile(
    private val folder: File,
) {
    private val file = File(folder, "key")

    /** Makes a new key when there is none or the file is damaged. Android knows nothing about that one yet. */
    @Throws(IOException::class)
    fun load(): AdbKey = read() ?: create()

    private fun read(): AdbKey? =
        try {
            DataInputStream(file.inputStream()).use { input ->
                parse(input.part(), input.part())
            }
        } catch (_: IOException) {
            null
        } catch (_: GeneralSecurityException) {
            null
        }

    private fun DataInputStream.part(): ByteArray {
        val size = readInt()
        if (size !in 1..MAX_PART) throw IOException("damaged")
        return ByteArray(size).also(::readFully)
    }

    private fun parse(
        key: ByteArray,
        certificate: ByteArray,
    ) = AdbKey(
        KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(key)),
        CertificateFactory.getInstance("X.509").generateCertificate(certificate.inputStream()),
    )

    private fun create(): AdbKey {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(KEY_BITS) }.generateKeyPair()
        val algorithm = AlgorithmIdentifier(PKCSObjectIdentifiers.sha256WithRSAEncryption, DERNull.INSTANCE)
        val name = X500Name("CN=adb")
        val body =
            V3TBSCertificateGenerator()
                .apply {
                    setSerialNumber(ASN1Integer(BigInteger.ONE))
                    setSignature(algorithm)
                    setIssuer(name)
                    setSubject(name)
                    // Wide enough for a phone with a wrong clock. Android looks only at the key.
                    setStartDate(Time(Date(0)))
                    setEndDate(Time(Date(YEAR_2049_MS)))
                    setSubjectPublicKeyInfo(SubjectPublicKeyInfo.getInstance(pair.public.encoded))
                }.generateTBSCertificate()
        val signature =
            Signature.getInstance("SHA256withRSA").run {
                initSign(pair.private)
                update(body.getEncoded("DER"))
                sign()
            }
        val certificate = DERSequence(arrayOf(body, algorithm, DERBitString(signature))).getEncoded("DER")
        save(pair.private.encoded, certificate)
        return parse(pair.private.encoded, certificate)
    }

    private fun save(vararg parts: ByteArray) {
        Files.createDirectories(folder.toPath())
        val new = File(folder, "key.new")
        FileOutputStream(new).use { output ->
            DataOutputStream(output).run {
                parts.forEach {
                    writeInt(it.size)
                    write(it)
                }
            }
            output.fd.sync()
        }
        Files.move(new.toPath(), file.toPath(), ATOMIC_MOVE)
    }

    private companion object {
        const val KEY_BITS = 2048
        const val MAX_PART = 1 shl 16
        const val YEAR_2049_MS = 2_493_072_000_000
    }
}
