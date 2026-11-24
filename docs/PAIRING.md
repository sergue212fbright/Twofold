# Pairing recovery

Install the latest signed APK over your existing app. Keep the app's data.
A fresh pairing to a slot replaces that slot's previous phone credential. Use
separate slots for the two people; generating an invitation alone does not
revoke the current pairing. Invitations expire after 24 hours and are one-use,
with a same-device retry allowed while that new credential remains active.

If refreshing returns HTTP 401, choose **Re-pair**, or open Settings >
Connection & privacy > **Reconnect this phone**. This keeps unsent moments,
settings and the ntfy subscription. Generate an invitation for your original slot:

```bash
sudo docker exec twofold python -m twofold.admin invite 1 "Mike"
```

Use your final HTTPS Twofold address and enter the invitation on the phone.
Pairing now checks a protected endpoint using the saved credential before
reporting success. If verification fails, retry the staged invitation on the
same phone. Do not reuse that invitation on another device or app profile.
Unsent moments remain blocked if the invitation belongs to another slot/server.

Disconnect removes local pairing and cached previews when the outbox is empty.
It attempts remote revocation and explicitly reports if that could not be
confirmed. When the outbox is nonempty, use Reconnect instead. Do not clear app
data or uninstall if you need to retain queued photos.

## Diagnose a continuing 401

Note the complete error, request method/path, and **Pairing ID** in the error or
Connection & privacy screen. The ID is the first 12 hexadecimal characters of
the credential's SHA-256 hash. Compare it with this read-only database query:

```bash
sudo docker exec -i twofold python - <<'PY'
import os, sqlite3, json
path = os.path.join(os.getenv("TWOFOLD_DATA", "/data"), "twofold.sqlite3")
with sqlite3.connect(f"file:{path}?mode=ro", uri=True) as db:
    db.row_factory = sqlite3.Row
    rows = db.execute("""
        SELECT slot, active, substr(hash, 1, 12) AS pairing_id,
               datetime(created, 'unixepoch') AS paired_utc
        FROM devices ORDER BY created DESC, rowid DESC LIMIT 6
    """)
    print(json.dumps([dict(row) for row in rows], indent=2))
PY
```

If the phone's ID matches an inactive row, that credential was revoked. Re-pair
to the intended slot. No match suggests the phone and inspected database have
different credentials or may be reaching different server instances. An active
matching ID with a continuing 401 needs proxy/routing and origin-header checks;
the database by itself cannot prove the bearer header arrived at that instance.
The ID is a diagnostic hint, not a proof of identity. Do not share raw tokens,
invitation codes, API keys, a full database, or decrypted vault contents.

An unrecognized 401/403 may originate from a reverse proxy or access rule.
Check the request against your Cloudflare rules/logs and confirm the tunnel
points to the intended Twofold instance. Keep HTTPS certificate validation and
credential checks enabled. A share-to-reveal 403 is a normal gate and requires
sharing a moment, not pairing again. Ordinary access logs are disabled, so an
empty `docker logs` output does not establish whether a request arrived.
