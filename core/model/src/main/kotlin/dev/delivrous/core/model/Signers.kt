package dev.delivrous.core.model

import kotlinx.serialization.Serializable

/**
 * One signing certificate of an APK. [commonName] is the certificate's CN,
 * used for plain wording such as "Signed by Larry Dewey's key".
 */
@Serializable
data class Signer(val digest: CertDigest, val commonName: String? = null)

/**
 * The signing key an app must keep. Set when the app is first installed or
 * adopted; every later install must carry exactly these certificates.
 */
@Serializable
data class Pin(
    val packageName: String,
    val signers: Set<CertDigest>,
    val pinnedAtEpochMs: Long,
    val commonName: String? = null,
) {
    init {
        require(signers.isNotEmpty()) { "a pin holds at least one certificate" }
    }
}
