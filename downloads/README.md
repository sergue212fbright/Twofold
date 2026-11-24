# Twofold downloads

Latest Android app: **0.1.0-alpha.6**, versionCode 5. Install over the existing
Twofold app with the original signing certificate; do not uninstall.

This release verifies the saved credential before reporting pairing success,
adds queue-preserving reconnect, allows local disconnect after remote 401, and
adds safe pairing diagnostics. Alpha.5 camera/retake/location fixes are included.
It improves recovery; the cause of a particular deployment's 401 still needs
verification. See ../docs/PAIRING.md and ../BUILD-INFO.txt.

The **alpha.4 Docker server remains compatible**. Keep your working Compose,
Immich and ntfy setup. The alpha.6 source ZIP contains matching Android source,
compatible server, tests, wrapper, licenses and docs. Earlier downloads remain.

Verify downloaded files with `sha256sum -c SHA256SUMS`. Private signing keys,
passwords, API keys and photos are excluded from the repository and downloads.
