package dev.delivrous.engine.verify.testing

import java.io.File
import java.nio.file.Files
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap

/** A throwaway signing key and its self-signed certificate. */
class TestKey(val name: String, val privateKey: PrivateKey, val certificate: X509Certificate)

/**
 * Makes signing keys with the JDK's keytool, so tests need no certificate
 * library. Keys are cached per name for the test run.
 */
object TestKeys {
    private val cache = ConcurrentHashMap<String, TestKey>()
    private const val PASSWORD = "test-only"

    fun named(name: String): TestKey = cache.getOrPut(name) { generate(name) }

    private fun generate(name: String): TestKey {
        val dir = Files.createTempDirectory("delivrous-key").toFile()
        val store = File(dir, "k.p12")
        val keytool = File(System.getProperty("java.home"), "bin/keytool").path
        val proc = ProcessBuilder(
            keytool, "-genkeypair", "-keystore", store.path, "-storetype", "PKCS12",
            "-storepass", PASSWORD, "-keypass", PASSWORD, "-alias", "k",
            "-keyalg", "EC", "-groupname", "secp256r1", "-validity", "3650",
            "-dname", "CN=$name, O=Delivrous tests",
        ).redirectErrorStream(true).start()
        val output = proc.inputStream.bufferedReader().readText()
        check(proc.waitFor() == 0) { "keytool failed: $output" }
        val ks = KeyStore.getInstance("PKCS12")
        store.inputStream().use { ks.load(it, PASSWORD.toCharArray()) }
        val key = ks.getKey("k", PASSWORD.toCharArray()) as PrivateKey
        val cert = ks.getCertificate("k") as X509Certificate
        dir.deleteRecursively()
        return TestKey(name, key, cert)
    }
}
