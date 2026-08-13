# Task 3 Report: Administrator Authentication, Draft CRUD and Assets

## Status

`DONE`

Implementation, focused Compose/PostgreSQL verification, final packaged-image build, and the no-mount full suite are complete. The packaged verification evidence is recorded in the closure section below.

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

That interrupted verification was subsequently completed without source changes; see **Packaged Verification Closure** below.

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

No outstanding Task 3 verification concern remains. The packaged full suite emits one upstream Starlette/FastAPI test-client deprecation warning. Deployment must still replace the development `SECRET_KEY` and example Fernet key with strong unique environment values.

## Packaged Verification Closure

The previously reported packaged-image concern was closed without changing application source or business behavior.

Generated-file cleanup preview:

```powershell
git clean -nd -- apps/api/src/iptv_api/__pycache__/ apps/api/src/iptv_api/routes/__pycache__/ apps/api/src/iptv_api/services/__pycache__/ apps/api/tests/__pycache__/
```

Exact output:

```text
Would remove apps/api/src/iptv_api/__pycache__/
Would remove apps/api/src/iptv_api/routes/__pycache__/
Would remove apps/api/src/iptv_api/services/__pycache__/
Would remove apps/api/tests/__pycache__/
```

Generated-file cleanup:

```powershell
git clean -fd -- apps/api/src/iptv_api/__pycache__/ apps/api/src/iptv_api/routes/__pycache__/ apps/api/src/iptv_api/services/__pycache__/ apps/api/tests/__pycache__/
```

Exact output:

```text
Removing apps/api/src/iptv_api/__pycache__/
Removing apps/api/src/iptv_api/routes/__pycache__/
Removing apps/api/src/iptv_api/services/__pycache__/
Removing apps/api/tests/__pycache__/
```

Packaged image build:

```powershell
docker compose --progress plain build api
```

Exact completion output (`exit code 0`, wall time `217.8 seconds`):

```text
#17 203.6 Successfully built iptv-api
#17 208.1 Successfully installed Mako-1.4.1 MarkupSafe-3.0.3 alembic-1.19.1 annotated-doc-0.0.5 annotated-types-0.8.0 anyio-4.14.2 argon2-cffi-23.1.0 argon2-cffi-bindings-25.1.0 asyncpg-0.31.0 certifi-2026.7.22 cffi-2.1.1 click-8.4.2 cryptography-45.0.7 fastapi-0.141.1 greenlet-3.5.5 h11-0.16.0 httpcore-1.0.9 httptools-0.8.0 httpx-0.28.1 idna-3.18 iniconfig-2.3.0 iptv-api-0.1.0 packaging-26.3 pillow-12.3.0 pluggy-1.6.0 pycparser-3.0 pydantic-2.13.4 pydantic-core-2.46.4 pydantic-settings-2.15.0 pygments-2.20.0 pytest-8.4.2 pytest-asyncio-0.26.0 python-dotenv-1.2.2 python-multipart-0.0.32 pyyaml-6.0.3 sqlalchemy-2.0.52 starlette-1.6.0 typing-extensions-4.16.0 typing-inspection-0.4.4 uvicorn-0.52.1 uvloop-0.22.1 watchfiles-1.2.0 websockets-17.0.1
#17 DONE 209.5s
#18 exporting to image
#18 exporting layers
#18 exporting layers 4.1s done
#18 exporting manifest sha256:4276cf866dccb235a4172ebfa91f3f9c8f2b4debdb2777eb0f23baf0fc18c2b6 0.0s done
#18 exporting config sha256:50238a5e476c3bad46eb68960fe80c5922c55994b644f7cc3fdf525a2db0a45d 0.0s done
#18 exporting attestation manifest sha256:429b8172299d561141ab67dfe9b3b53af77abd01a6a0906c9eadd7f0756cb875 0.0s done
#18 exporting manifest list sha256:97936c9f896f53304b152de534a8b972d64aaf654819945f668c2978c55705bf 0.0s done
#18 naming to docker.io/library/iptv-implementation-api:latest done
#18 unpacking to docker.io/library/iptv-implementation-api:latest
#18 unpacking to docker.io/library/iptv-implementation-api:latest 0.8s done
#18 DONE 5.1s
#19 resolving provenance for metadata file
#19 DONE 0.0s
 Image iptv-implementation-api Building
 Image iptv-implementation-api Built
```

Full no-mount packaged-image suite:

```powershell
docker compose run --rm api pytest -q
```

Exact output (`exit code 0`, wall time `12.5 seconds`):

```text
...............................                                          [100%]
=============================== warnings summary ===============================
../usr/local/lib/python3.12/site-packages/fastapi/testclient.py:1
  /usr/local/lib/python3.12/site-packages/fastapi/testclient.py:1: StarletteDeprecationWarning: Using `httpx` with `starlette.testclient` is deprecated; install `httpx2` instead.
    from starlette.testclient import TestClient as TestClient  # noqa

-- Docs: https://docs.pytest.org/en/stable/how-to/capture-warnings.html
31 passed, 1 warning in 8.94s
 Container iptv-implementation-postgres-1 Running
 Container iptv-implementation-mediamtx-1 Running
 Container iptv-implementation-mediamtx-1 Waiting
 Container iptv-implementation-postgres-1 Waiting
 Container iptv-implementation-postgres-1 Healthy
 Container iptv-implementation-mediamtx-1 Healthy
 Container iptv-implementation-api-run-c027dbccab97 Creating
 Container iptv-implementation-api-run-c027dbccab97 Created
```

The warning is an upstream Starlette/FastAPI test-client deprecation notice. It did not fail the suite and did not expose a Task 3 business-behavior bug.

## Fix Round 1/5: Session Revocation and Cookie Security

Status: `DONE`

### Findings Addressed

1. Logout now revokes the exact server-side administrator session before deleting the browser cookie. Replaying a captured cookie immediately returns 401.
2. Password change revokes every active server-side session for the administrator and retains the signed-cookie password-hash binding, so all prior sessions fail even if a revocation row were unavailable.
3. The database stores only `SHA-256(session_cookie)`, administrator ID, expiry and revocation timestamps. Raw signed session cookies and CSRF tokens are not persisted.
4. `SESSION_COOKIE_SECURE` is an explicit boolean setting. It defaults to `false` for the approved Windows 11/Docker Desktop HTTP demo and is documented as mandatory `true` when HTTPS is enabled. Login issuance and cookie deletion both use the setting. `HttpOnly`, `SameSite=Lax`, path scoping, signed expiry and CSRF checks remain in place.

### RED Evidence

Command:

```powershell
docker compose run --rm --volume "${apiPath}:/app" api pytest tests/test_auth.py -q
```

Exact result before implementation (`exit code 1`):

```text
..F......F                                                               [100%]
FAILED tests/test_auth.py::test_login_cookie_secure_attribute_follows_setting[true-True]
E       AssertionError: assert ('secure' in {'httponly', 'max-age=28800', 'path=/api/v1/admin', 'samesite=lax'}) is True
FAILED tests/test_auth.py::test_logout_revokes_a_captured_cookie
E       assert 200 == 401
2 failed, 8 passed in 4.03s
```

Hash-only persistence RED command:

```powershell
docker compose run --rm --volume "${apiPath}:/app" api pytest tests/test_auth.py::test_login_persists_only_a_hash_of_the_session_cookie -q
```

Exact result before login persistence was wired (`exit code 1`):

```text
FAILED tests/test_auth.py::test_login_persists_only_a_hash_of_the_session_cookie
E       assert 0 == 1
1 failed in 1.12s
```

The two-client password-change test already returned 401 for both copied cookies through password-hash binding. It was strengthened after GREEN to additionally assert that both persisted session rows receive `revoked_at`.

### Migration

Command:

```powershell
docker compose run --rm --volume "${apiPath}:/app" api alembic upgrade head
```

Exact migration output (`exit code 0`):

```text
INFO  [alembic.runtime.migration] Context impl PostgresqlImpl.
INFO  [alembic.runtime.migration] Will assume transactional DDL.
INFO  [alembic.runtime.migration] Running upgrade 0003_current_version_pointer -> 0004_admin_sessions, Add revocable administrator sessions.
```

Migration `0004_admin_sessions` adds `admin_sessions` with a unique 64-character token hash, administrator foreign key/index, expiry, revocation and creation timestamps.

### GREEN Evidence

Authentication coverage:

```powershell
docker compose run --rm --volume "${apiPath}:/app" api pytest tests/test_auth.py -q
```

Exact result:

```text
...........                                                              [100%]
11 passed in 4.27s
```

Complete Task 3 focused suite:

```powershell
docker compose run --rm --volume "${apiPath}:/app" api pytest tests/test_auth.py tests/test_drafts.py -q
```

Exact result:

```text
..................................                                       [100%]
34 passed in 12.20s
```

Strengthened bulk-revocation test:

```powershell
docker compose run --rm --volume "${apiPath}:/app" api pytest tests/test_auth.py::test_password_change_invalidates_all_captured_sessions -q
```

Exact result:

```text
.                                                                        [100%]
1 passed in 1.22s
```

### Packaged Verification

The first package build attempt failed at the external package-index boundary before application build because pip temporarily returned no distribution for the unchanged valid requirement `cryptography>=44,<46`. The prior packaged image reported `cryptography 45.0.7`. An identical retry resolved and installed `cryptography-45.0.7`; no dependency or source workaround was applied.

Successful retry command:

```powershell
docker compose --progress plain build api
```

Exact completion (`exit code 0`, wall time `260.8 seconds`):

```text
#17 241.2 Successfully built iptv-api
#17 245.1 Successfully installed ... cryptography-45.0.7 ... iptv-api-0.1.0 ...
#17 DONE 251.9s
#18 exporting manifest list sha256:89aad6f2797053c080b8f58b757e2db97b784cd064d443e0f4bfd569642c146b 0.0s done
#18 naming to docker.io/library/iptv-implementation-api:latest done
#18 DONE 4.9s
#19 DONE 0.0s
 Image iptv-implementation-api Building
 Image iptv-implementation-api Built
```

Full no-mount packaged suite:

```powershell
docker compose run --rm api pytest -q
```

Exact result (`exit code 0`, wall time `14.8 seconds`):

```text
....................................                                     [100%]
=============================== warnings summary ===============================
../usr/local/lib/python3.12/site-packages/fastapi/testclient.py:1
  /usr/local/lib/python3.12/site-packages/fastapi/testclient.py:1: StarletteDeprecationWarning: Using `httpx` with `starlette.testclient` is deprecated; install `httpx2` instead.
    from starlette.testclient import TestClient as TestClient  # noqa

-- Docs: https://docs.pytest.org/en/stable/how-to/capture-warnings.html
36 passed, 1 warning in 11.11s
```

### Files Changed in Round 1

```text
.env.example
compose.yaml
apps/api/alembic/versions/0004_admin_sessions.py
apps/api/src/iptv_api/config.py
apps/api/src/iptv_api/dependencies.py
apps/api/src/iptv_api/models.py
apps/api/src/iptv_api/routes/admin_auth.py
apps/api/src/iptv_api/security.py
apps/api/tests/test_auth.py
```

No publication, probing, streaming runtime, terminal, asset or draft business behavior was changed. The deferred minor concerning tracked `.superpowers` content remains intentionally untouched for final cleanup.
