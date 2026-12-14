package com.don.omniremotetv

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.KeyManager
import javax.net.ssl.KeyManagerFactory

class CertificateManager(private val context: Context) {

    private val keyStoreFile = File(context.filesDir, "omni_remote_tv_keystore.p12")
    private val password = "omniremotetv".toCharArray()
    private val alias = "omni_tv_client_cert"

    fun getOrCreateClientCertificate(): Pair<X509Certificate, Array<KeyManager>> {
        val keyStore = KeyStore.getInstance("PKCS12")
        if (keyStoreFile.exists()) {
            FileInputStream(keyStoreFile).use { fis ->
                keyStore.load(fis, password)
            }
        } else {
            keyStore.load(null, password)
            val keyPairGenerator = KeyPairGenerator.getInstance("RSA")
            keyPairGenerator.initialize(2048, SecureRandom())
            val keyPair = keyPairGenerator.generateKeyPair()
            val cert = generateSelfSignedX509(keyPair)
            keyStore.setKeyEntry(alias, keyPair.private, password, arrayOf(cert))
            FileOutputStream(keyStoreFile).use { fos ->
                keyStore.store(fos, password)
            }
        }

        val cert = keyStore.getCertificate(alias) as X509Certificate
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(keyStore, password)
        return Pair(cert, kmf.keyManagers)
    }

    private fun generateSelfSignedX509(keyPair: KeyPair): X509Certificate {
        val now = System.currentTimeMillis()
        val notBefore = Date(now - 86400_000L)
        val notAfter = Date(now + 3650L * 86400_000L)

        val serial = BigInteger(64, SecureRandom()).abs()
        val dn = encodeName("OmniRemoteTV")
        val validity = encodeSequence(encodeUtcTime(notBefore) + encodeUtcTime(notAfter))
        val spki = keyPair.public.encoded
        val version = encodeContextExplicit(0, encodeInteger(BigInteger.valueOf(2)))
        val sigAlg = encodeSequence(
            byteArrayOf(0x06, 0x09, 0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x0B, 0x05, 0x00)
        )

        val tbsCert = encodeSequence(version + encodeInteger(serial) + sigAlg + dn + validity + dn + spki)

        val signature = Signature.getInstance("SHA256withRSA")
        signature.initSign(keyPair.private)
        signature.update(tbsCert)
        val sigBytes = signature.sign()

        val bitStringSig = encodeBitString(sigBytes)
        val fullCertDer = encodeSequence(tbsCert + sigAlg + bitStringSig)

        val cf = CertificateFactory.getInstance("X.509")
        return cf.generateCertificate(fullCertDer.inputStream()) as X509Certificate
    }

    private fun encodeName(cn: String): ByteArray {
        val oid = byteArrayOf(0x06, 0x03, 0x55, 0x04, 0x03)
        val utf8 = encodeUtf8String(cn)
        val atv = encodeSequence(oid + utf8)
        val rdn = encodeSet(atv)
        return encodeSequence(rdn)
    }

    private fun encodeUtcTime(date: Date): ByteArray {
        val sdf = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        val bytes = sdf.format(date).toByteArray(Charsets.US_ASCII)
        return byteArrayOf(0x17) + encodeLength(bytes.size) + bytes
    }

    private fun encodeUtf8String(s: String): ByteArray {
        val bytes = s.toByteArray(Charsets.UTF_8)
        return byteArrayOf(0x0C) + encodeLength(bytes.size) + bytes
    }

    private fun encodeInteger(bi: BigInteger): ByteArray {
        val bytes = bi.toByteArray()
        return byteArrayOf(0x02) + encodeLength(bytes.size) + bytes
    }

    private fun encodeBitString(bytes: ByteArray): ByteArray {
        return byteArrayOf(0x03) + encodeLength(bytes.size + 1) + byteArrayOf(0x00) + bytes
    }

    private fun encodeSequence(content: ByteArray): ByteArray {
        return byteArrayOf(0x30) + encodeLength(content.size) + content
    }

    private fun encodeSet(content: ByteArray): ByteArray {
        return byteArrayOf(0x31) + encodeLength(content.size) + content
    }

    private fun encodeContextExplicit(tag: Int, content: ByteArray): ByteArray {
        return byteArrayOf((0xA0 or tag).toByte()) + encodeLength(content.size) + content
    }

    private fun encodeLength(len: Int): ByteArray {
        val out = ByteArrayOutputStream()
        if (len < 128) {
            out.write(len)
        } else if (len <= 0xFF) {
            out.write(0x81)
            out.write(len)
        } else {
            out.write(0x82)
            out.write((len shr 8) and 0xFF)
            out.write(len and 0xFF)
        }
        return out.toByteArray()
    }

    fun getPublicKeyModulusAndExponent(cert: X509Certificate): Pair<ByteArray, ByteArray> {
        val rsaPub = cert.publicKey as RSAPublicKey
        val mod = rsaPub.modulus.toByteArray().let {
            if (it.size > 1 && it[0] == 0.toByte()) it.copyOfRange(1, it.size) else it
        }
        val exp = rsaPub.publicExponent.toByteArray().let {
            if (it.size > 1 && it[0] == 0.toByte()) it.copyOfRange(1, it.size) else it
        }
        return Pair(mod, exp)
    }
}
