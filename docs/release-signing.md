# Release signing

Release APKs are signed in CI with Delivrous's own key. It is a new key,
never the Gneist app's: Android derives a WebAuthn origin from the signing
certificate, so sharing a key would make the two apps indistinguishable to a
forge (see `gneist-app-grants.md`).

- Certificate SHA-256: see [`release-signing-cert.sha256`](../release-signing-cert.sha256).
  The release workflow refuses to publish an APK signed by anything else.
- Subject: `CN=Larry Dewey, O=Delivrous`, RSA 4096, valid until 2059.
- The keystore lives only in the repository secrets `RELEASE_KEYSTORE_BASE64`,
  `RELEASE_KEYSTORE_PASSWORD`, `RELEASE_KEY_ALIAS` and `RELEASE_KEY_PASSWORD`,
  and in the owner's password manager. It never enters the repository.

Losing the key means every installed copy must be uninstalled to take a
newer release. Rotating it later uses APK Signature Scheme v3 key rotation,
which Delivrous accepts when the new APK carries proof signed by the old key.
