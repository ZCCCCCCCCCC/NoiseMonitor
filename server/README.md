# NoiseMonitor self-hosted receiver

One Python process, SQLite WAL, and SHA-256-addressed WAV/ZIP files. No browser UI. Keep the receiver private: a single bearer token grants **all read and write access**, including audio and import. Protect and rotate the token; don't distribute the same token to untrusted devices.

## Deploy with HTTPS

1. Choose a domain that resolves to your server. Put NOISEMONITOR_DOMAIN (hostname only) in server/.env. Configure your firewall for inbound 80/443, or use a private reverse proxy serving a certificate trusted by Android.
2. In this directory, securely create a token without showing its value on screen:

       umask 077
       mkdir -p secrets
       python3 -c 'import secrets; print(secrets.token_urlsafe(48))' > secrets/token.txt

   Do not put this secret in the repository. Copy/paste the token securely into the handset settings. Hostname and token are never shipped as defaults.
3. Run docker compose up -d. Caddy handles HTTPS certificate acquisition for the configured hostname; the receiver has no published port. The handset address should be https:// followed by your hostname. Keep audio off unless you want WAVs copied.
4. Check curl https://YOUR_HOST/healthz and the app's sync status. Check host free space periodically. Back up volumes: stop the receiver briefly for a consistent backup of SQLite and blobs together, then restart. No auto-delete, dedup only identical file content.

Python 3.10+ supports a local test/dev launch with NOISEMONITOR_TOKEN_FILE and python station.py; by default it binds 127.0.0.1:8080. Do not expose this HTTP port to the Internet.

## API

All endpoints except GET /healthz require an Authorization header of Bearer followed by the token. POST/PUT bodies need Content-Length (no chunked encoding). Use upper/lower time bounds from_ms/to_ms as UTC Unix milliseconds, inclusive/exclusive, for the stored timestamps.

| Method and path | Purpose |
| --- | --- |
| POST /v1/batch | Atomic JSON batch; accepted count includes duplicates; newer revisions replace the record. |
| POST /v1/heartbeat | Store latest device heartbeat (not a time series). |
| GET /v1/devices | List known opaque device IDs. |
| GET /v1/heartbeat?device_id=... | Retrieve the latest device heartbeat. |
| GET /v1/records?device_id=...&session_id=...&from_ms=...&to_ms=... | JSON records, with optional session_id, stream, limits (default 250/max 1000) and offset. Use narrow fixed ranges for pagination. Query stream=sessions to discover sessions. |
| PUT /v1/audio/{device_id}/{session_id}/{filename} | Raw PCM WAV with X-Content-SHA256 (lowercase hex). Idempotent; HTTP 409 on a content conflict. |
| GET /v1/audio/{device_id}/{session_id} | WAV names, sizes and SHA-256, including imported audio. |
| GET /v1/audio/{device_id}/{session_id}/{filename} | Download a WAV. |
| GET /v1/export?device_id=...&session_id=...&from_ms=...&to_ms=... | ZIP containing lossless records.ndjson and compatible CSV views. WAVs downloaded separately. |
| POST /v1/import?device_id=... | Send a historical app ZIP as raw body (curl --data-binary @file.zip). The session ID deduplicates byte-identical archives. |
| GET /v1/import?device_id=...&session_id=... | Download original historical ZIP unchanged. |

Range export is intended for analysis, not to restore data to the Android app. Reconstructed monitor.csv leaves the legacy manual_marker cell empty; authoritative markers are in records.ndjson, events.csv and markers.csv. Original ZIPs preserve all entries (including charts and manual-audio folder structure); the searchable import indexes recognized CSVs and WAVs. Do not allocate active phone IDs to historical imports unless deliberately grouping records. Large exports require temporary disk space; request smaller date ranges on small servers. Limits: 2,000 records/8 MiB per batch, 256 MiB per WAV, 512 MiB per imported ZIP (up to 1 GiB unpacked).

### Local tests

Run python -m unittest discover -s server -v from the repository root. Fixtures are synthetic.
