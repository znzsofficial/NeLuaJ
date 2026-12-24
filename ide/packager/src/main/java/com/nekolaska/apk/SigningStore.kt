package com.nekolaska.apk

import org.bouncycastle.asn1.x500.X500NameBuilder
import org.bouncycastle.asn1.x500.style.BCStyle
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Date
import java.util.concurrent.TimeUnit

/** Use BC for X.509 construction only. Key generation, signing and PKCS12 use platform JCA. */
internal fun generateSigningStore(
    alias: String, password: CharArray, commonName: String, organization: String,
    country: String, validityDays: Int
): ByteArray {
    require(validityDays > 0)
    val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    val subject = X500NameBuilder(BCStyle.INSTANCE)
        .addRDN(BCStyle.C, country)
        .addRDN(BCStyle.O, organization)
        .addRDN(BCStyle.CN, commonName)
        .build()
    val now = System.currentTimeMillis()
    val serial = BigInteger(128, SecureRandom()).add(BigInteger.ONE)
    val builder = JcaX509v3CertificateBuilder(
        subject, serial, Date(now), Date(now + TimeUnit.DAYS.toMillis(validityDays.toLong())),
        subject, pair.public
    )
    val signer = JcaContentSignerBuilder("SHA256withRSA").build(pair.private)
    val certificate = JcaX509CertificateConverter().getCertificate(builder.build(signer))
    certificate.verify(pair.public)
    val output = ByteArrayOutputStream()
    KeyStore.getInstance("PKCS12").apply {
        load(null, password)
        setKeyEntry(alias, pair.private, password, arrayOf(certificate))
        store(output, password)
    }
    return output.toByteArray().also { bytes ->
        val saved = KeyStore.getInstance("PKCS12").apply { load(bytes.inputStream(), password) }
        require(saved.getCertificate(alias) == certificate)
    }
}
