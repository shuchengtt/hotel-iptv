# Task 3 Report: Administrator Authentication, Draft CRUD and Assets

## Status

`DONE_WITH_CONCERNS`

Implementation and focused Compose/PostgreSQL verification are complete. The required final no-mount packaged-image full suite was not completed because the final image rebuild was interrupted by the user and the user then instructed that no further builds or tests be started.

## RED Evidence

Command:

```powershell
docker compose run --rm api pytest tests/test_auth.py tests/test_drafts.py -q
```

Initial result: exit 1, `5 failed, 11 passed, 10 errors in 5.26s`. New login and management requests returned 404 because the routes did not exist.

Server-side session expiry RED:

```powershell
docker compose run --rm --volume "${apiPath}:/app" api pytest tests/test_auth.py::test_signed_session_rejects_server_side_expiration -q
```

Result: exit 1. `create_session_token()` rejected the new deterministic `now_timestamp` argument, proving that signed cookies did not yet enforce server-side expiration.

Asset dimension mutation check:

```powershell
docker compose run --rm --volume "${apiPath}:/app" api pytest tests/test_drafts.py::test_asset_upload_rejects_dimension_above_4096 -q
```

With the dimension guard temporarily removed, the test failed because the API returned 201 instead of 422. The guard was restored and the same test passed.

## GREEN Evidence

Final focused command against current source, real Compose PostgreSQL and MediaMTX dependencies:

```powershell
docker compose run --rm --volume "${apiPath}:/app" api pytest tests/test_auth.py tests/test_drafts.py -q
```

Result: exit 0, `29 passed in 10.91s`.

Additional completed checks before the final source changes:

```text
py -3.12 -m compileall -q apps/api/src apps/api/tests  -> exit 0
docker compose config --quiet                         -> exit 0
git diff --check                                      -> exit 0 (line-ending warnings only)
docker compose --progress plain build api             -> exit 0 after dependency additions
```

The later final rebuild, needed to package the server-side session-expiry change, was interrupted and then explicitly prohibited from being restarted. Therefore no claim is made that the final committed source passed the no-mount packaged-image full suite.

## Route Contract

Management prefix: `/api/v1/admin`.

Authentication:

```text
POST /api/v1/admin/auth/login
GET  /api/v1/admin/auth/session
POST /api/v1/admin/auth/logout
POST /api/v1/admin/auth/password
```

Hotel draft:

```text
GET   /api/v1/admin/draft/hotel
PATCH /api/v1/admin/draft/hotel
```

Channel drafts:

```text
GET    /api/v1/admin/draft/channels
POST   /api/v1/admin/draft/channels
GET    /api/v1/admin/draft/channels/{channel_id}
PATCH  /api/v1/admin/draft/channels/{channel_id}
DELETE /api/v1/admin/draft/channels/{channel_id}
```

Announcement drafts:

```text
GET    /api/v1/admin/draft/announcements
POST   /api/v1/admin/draft/announcements
GET    /api/v1/admin/draft/announcements/{announcement_id}
PATCH  /api/v1/admin/draft/announcements/{announcement_id}
DELETE /api/v1/admin/draft/announcements/{announcement_id}
```

Assets:

```text
GET    /api/v1/admin/assets
POST   /api/v1/admin/assets
GET    /api/v1/admin/assets/{asset_id}
DELETE /api/v1/admin/assets/{asset_id}
GET    /api/v1/admin/assets/content/{storage_key}
```

Successful login and session responses return `csrf_token`. Authenticated mutating routes require the exact header `X-CSRF-Token`; login is the necessary exception because no CSRF token exists before authentication.

## Security Decisions

- Argon2 verifies and hashes administrator passwords.
- The HTTP-only `iptv_admin_session` cookie is HMAC-SHA256 signed, `SameSite=Lax`, scoped to `/api/v1/admin`, and has both browser `Max-Age` and signed server-side expiration of eight hours.
- The signed payload binds to a SHA-256 version of the current password hash. Password changes therefore invalidate the current cookie and every previously issued cookie without a session table.
- Five failed passwords set `locked_until` to 15 minutes. Login success, failure, locked attempts, and password changes create audit rows without passwords or source secrets.
- Fernet with `SOURCE_ENCRYPTION_KEY` encrypts source passwords and every source-header value before persistence. Responses expose only `********` for configured secrets.
- Source URLs are returned with userinfo and query values masked. Validation responses omit request input so credential-bearing URLs are not echoed by FastAPI validation output. No source credentials are logged by these routes.
- PublishedVersion and CurrentPublishedVersion are never written by draft endpoints.
- Assets accept only decoded JPEG, PNG, or WebP content up to 8 MiB and 4096x4096. Storage keys are UUID-derived, filenames are sanitized, and content is served only after an exact Asset row lookup plus a resolved-path containment check.
- The application async engine uses `NullPool` to prevent asyncpg connections from crossing event loops in ASGI integration tests.

## Files

Created:

```text
apps/api/src/iptv_api/security.py
apps/api/src/iptv_api/dependencies.py
apps/api/src/iptv_api/routes/__init__.py
apps/api/src/iptv_api/routes/admin_auth.py
apps/api/src/iptv_api/routes/admin_content.py
apps/api/src/iptv_api/services/__init__.py
apps/api/src/iptv_api/services/assets.py
apps/api/src/iptv_api/services/audit.py
apps/api/tests/test_auth.py
```

Modified:

```text
apps/api/pyproject.toml
apps/api/src/iptv_api/db.py
apps/api/src/iptv_api/main.py
apps/api/tests/test_drafts.py
```

No migration, persistence model, published snapshot, publication, probing, runtime, or terminal feature was added.

## Concerns

1. The final no-mount packaged-image full suite remains unverified. Required next commands are:

```powershell
docker compose --progress plain build api
docker compose run --rm api pytest -q
```

2. The default local `SECRET_KEY` and example Fernet key are development values. Deployment must provide strong unique values through environment configuration.

3. Python `__pycache__` directories created by local syntax checks remain untracked in the worktree; they are intentionally excluded from the commit.
