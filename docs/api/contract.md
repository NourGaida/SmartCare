# SmartCare API contract

Status legend: **IMPLEMENTED** means the route exists in the Java source under `middleware/**/src`. **PLANNED** means the route is a candidate only; it is not evidence of an endpoint. `docs/frontend/api-proposal.md` is used only as a source of candidate paths, never as evidence that a route exists.

> **Two-WAR layout (30 November 2026).** Care resources are served by `api-1.0.war`
> (context root `/smartcare`, JAX-RS `/api` → `/smartcare/api/...`). Identity resources
> (`auth/*`, `session`) moved to `iam-1.0.war` (context root `/iam`, JAX-RS `/api` →
> `/iam/api/...`). Both are on the same HTTPS origin, so the `SMARTCARE_SESSION` cookie
> (`Path=/`) reaches both. The API WAR validates that cookie by calling IAM's private
> `POST /iam/api/internal/sessions/introspect` on the IAM JVM's private listener with the
> `X-SmartCare-Service-Token`. The edge blocks that path from public traffic. Below,
> `/api/auth/...` and `/api/session` therefore mean `/iam/api/auth/...` and `/iam/api/session`.

Base path: JAX-RS is mounted at `/api` (`SmartCareApplication.java:6`). The WAR adds the `/smartcare` context root, so the internal WildFly URL is `/smartcare/api/...`; the local Nginx profile exposes the same resources as `/api/...` and IAM as `/iam/api/...`.

Status was derived from these real sources:

- `middleware/api/src/main/java/com/smartcare/api/SmartCareApplication.java`
- `middleware/api/src/main/java/com/smartcare/api/HealthSource.java`
- `middleware/api/src/main/java/com/smartcare/api/DatabaseHealthSource.java`
- `middleware/api/src/main/java/com/smartcare/api/IngestionHealthSource.java`
- `middleware/api/src/main/java/com/smartcare/api/PatientMeasurementsResource.java`
- `middleware/api/src/main/java/com/smartcare/api/CareResource.java`
- `middleware/api/src/main/java/com/smartcare/api/MyPredictionsResource.java`
- `middleware/api/src/main/java/com/smartcare/api/AdminIngestionResource.java`
- `middleware/api/src/main/java/com/smartcare/api/MeasurementCsv.java`
- `middleware/api/src/main/java/com/smartcare/api/paging/PageQuery.java` and `Cursor.java`
- `middleware/api/src/main/java/com/smartcare/api/audit/AuditFilter.java`
- `middleware/core/src/main/java/com/smartcare/core/web/RequestIdServletFilter.java` and `RequestContext.java`
- `middleware/iam/src/main/java/com/smartcare/iam/web/AuthResource.java`
- `middleware/iam/src/main/java/com/smartcare/iam/web/SessionResource.java`
- `middleware/iam/src/main/java/com/smartcare/iam/web/IntrospectionResource.java`
- `middleware/api/src/main/java/com/smartcare/api/security/SecurityFilter.java`

## Authentication and common errors

- Session cookie: `SMARTCARE_SESSION` by default (`SessionSettings.java:7-9`), `HttpOnly`, `SameSite=Strict`, `Path=/`, `Secure` when configured.
- CSRF: `GET`, `HEAD` and `OPTIONS` are safe. Every other method requires header `X-CSRF-Token` matching the session token (`SecurityFilter.java:28`, `:50-54`).
- Role values returned by the server are `PATIENT`, `PROFESSIONAL` and `ADMIN`.
- `SecurityFilter` checks only that the session is valid, and the CSRF token on non-safe methods. Roles are checked in the resources: `PATIENT` on `/api/me/*`, `PROFESSIONAL` plus an assignment to the patient in the path on `/api/patients/*`, `ADMIN` on `/api/admin/ingestion`.
- Request ID (TASK 04): every response of both WARs carries `X-Request-Id`. A client may send its own `X-Request-Id`: a UUID or 32 hexadecimal characters is kept (in lower case), anything else is replaced by a new UUID. The same ID is on every WildFly log line of the request (` rid=<id>` after the thread name), in the audit events the request writes, and on the API's introspection call to IAM, which keeps it for its own log lines.
- Client name: the optional `X-SmartCare-Client` header names the calling app in audit events: `web` when absent, `unknown` when it is not 1 to 32 characters of `a-z`, `0-9`, `.`, `_` or `-` (upper case is lowered).
- Audit trail: see [Audit trail](#audit-trail-task-04) and [ADR-0015](../decisions/ADR-0015-bounded-reads-and-audit-trail.md).

All error JSON below has `Content-Type: application/json` and the shape `{"error":"<code>","message":"<text>"}`.

| Status | Code | When |
| --- | --- | --- |
| 400 | `invalid_window` | `from` or `to` is not an ISO-8601 instant, `from` is not earlier than `to`, or `status=open` comes with a window |
| 400 | `window_too_large` | the window is longer than 7 days |
| 400 | `invalid_limit` | `limit` is not a positive whole number (larger values are capped, not refused) |
| 400 | `invalid_cursor` | the cursor does not decode (too long, not base64url, not a position this API writes) |
| 400 | `invalid_status` | an alert `status` other than `open` or `all` |
| 400 | `invalid_note` | an acknowledgement note that is empty or longer than 500 characters |
| 400 | `invalid_scenario` | a simulation scenario other than `normal`, `spike`, `sustained` or `invalid` |
| 400 | `invalid_request` | a body that is not the expected JSON |
| 400 | `invalid_name`, `invalid_email`, `invalid_password` | IAM signup validation |
| 401 | `unauthorized` | no session cookie, or an unknown or expired session |
| 401 | `invalid_credentials` | IAM login with a wrong email or password, or an inactive account |
| 403 | `csrf_invalid` | a non-safe method without the session's `X-CSRF-Token` |
| 403 | `forbidden` | the wrong role, a patient outside the professional's assignments, or a device not enabled for simulation |
| 404 | `not_found` | an alert or a simulation that does not belong to the patient in the path |
| 409 | `email_in_use` | IAM signup with an email that is already registered |
| 409 | `simulation_busy` | a scenario is still running for the patient |
| 429 | `too_many_attempts` | IAM login throttling (5 failures per email or per address in 15 minutes) |
| 503 | `audit_unavailable` | a state change whose audit event could not be written; nothing was changed |
| 503 | `care_unavailable`, `measurements_unavailable`, `predictions_unavailable`, `identity_unavailable`, `signup_unavailable`, `login_unavailable`, `simulation_unavailable` | MongoDB, IAM or the simulator is unavailable |

A professional who is not assigned to the patient in the path gets 403 whether or not the patient exists. An unknown path with a valid session gets the container's default 404, which has no JSON contract; without a session, `SecurityFilter` answers 401 first.

## Route index

"Audited" says which calls write an `audit_events` row: every call, only the 401 and 403 answers, or none (ADR-0015).

| Status | Method | Path | May call | Audited |
| --- | --- | --- | --- | --- |
| IMPLEMENTED | GET | `/api/health` | Public | no |
| IMPLEMENTED | GET | `/api/health/database` | Public | no |
| IMPLEMENTED | GET | `/api/health/ingestion` | Public (`status` and `connected` only) | no |
| IMPLEMENTED | GET | `/api/admin/ingestion` | `ADMIN` | no |
| IMPLEMENTED | GET | `/api/me/measurements` | `PATIENT` (own data) | 401/403 only |
| IMPLEMENTED | GET | `/api/me/measurements/export` | `PATIENT` (own data) | every call |
| IMPLEMENTED | GET | `/api/me/alerts` | `PATIENT` (own data) | 401/403 only |
| IMPLEMENTED | GET | `/api/me/devices` | `PATIENT` (own data) | 401/403 only |
| IMPLEMENTED | GET | `/api/me/latest-simulation` | `PATIENT` (own data) | 401/403 only |
| IMPLEMENTED | GET | `/api/me/predictions` | `PATIENT` (own data) | 401/403 only |
| IMPLEMENTED | GET | `/api/patients` | `PROFESSIONAL` (assigned patients only) | every call |
| IMPLEMENTED | GET | `/api/patients/{patientId}/measurements` | `PROFESSIONAL`, assigned | every call |
| IMPLEMENTED | GET | `/api/patients/{patientId}/measurements/export` | `PROFESSIONAL`, assigned | every call |
| IMPLEMENTED | GET | `/api/patients/{patientId}/alerts` | `PROFESSIONAL`, assigned | every call |
| IMPLEMENTED | POST | `/api/patients/{patientId}/alerts/{alertId}/acknowledgements` | `PROFESSIONAL`, assigned, CSRF | every call, written before the change |
| IMPLEMENTED | GET | `/api/patients/{patientId}/latest-simulation` | `PROFESSIONAL`, assigned | every call |
| IMPLEMENTED | POST | `/api/patients/{patientId}/simulations` | `PROFESSIONAL`, assigned, CSRF | every call, written before the start |
| IMPLEMENTED | GET | `/api/patients/{patientId}/simulations/{id}` | `PROFESSIONAL`, assigned | every call |
| IMPLEMENTED | POST | `/iam/api/auth/signup` | Public (always creates a `PATIENT`) | every call, written before the account |
| IMPLEMENTED | POST | `/iam/api/auth/login` | Public | every call (success, failure, throttled); success written before the session |
| IMPLEMENTED | POST | `/iam/api/auth/logout` (session cookie + CSRF header) | Any authenticated role | every call, written before the logout |
| IMPLEMENTED | GET | `/iam/api/session` | Any authenticated role | no |
| IMPLEMENTED | GET | `/iam/api/health`, `/iam/api/health/ready` | Public | no |
| IMPLEMENTED | POST | `/iam/api/internal/sessions/introspect` | The API WAR only (service token, loopback; 404 to others) | no |
| PLANNED | GET | `/api/me/device` | Patient only | |
| PLANNED | GET | `/api/patients/{id}` | Professional, assigned patient only | |
| PLANNED | GET | `/api/alerts` | Professional, assigned patients only | |
| PLANNED | GET | `/api/admin/accounts` | Admin | |
| PLANNED | POST | `/api/admin/accounts` | Admin | |
| PLANNED | PATCH | `/api/admin/accounts/{id}` | Admin | |
| PLANNED | GET | `/api/admin/assignments` | Admin | |
| PLANNED | POST | `/api/admin/assignments` | Admin | |
| PLANNED | DELETE | `/api/admin/assignments/{professionalId}/{patientId}` | Admin | |
| PLANNED | GET | `/api/admin/devices` | Admin | |
| PLANNED | POST | `/api/admin/devices` | Admin | |
| PLANNED | PATCH | `/api/admin/devices/{id}/assignment` | Admin | |
| PLANNED | POST | `/api/admin/devices/{id}/revocation` | Admin | |
| PLANNED | GET | `/api/admin/services` | Admin | |
| PLANNED | GET | `/api/admin/model` | Admin (metadata only) | |
| PLANNED | WebSocket | `/api/events` | Patient (own subject), professional (assigned patients), admin (metadata events only) | |

Every implemented route is a row of the authorization matrix (`ApiAuthorizationMatrix`, `IamAuthorizationMatrix`); a route added to the code without a row fails the build.

## Implemented routes

### GET `/api/health` — IMPLEMENTED

- Caller: public; no session or role check.
- Request: no JSON body.
- Success `200`:

```json
{"status":"ok"}
```

- Errors: 401/403 not applicable (public route). 404 has no JSON body in the current code; PLANNED 404 body is `{"error":"not_found","message":"Resource not found"}`.
- Source: `HealthSource.java:10-19`.

### GET `/api/health/database` — IMPLEMENTED

- Caller: public.
- Request: no JSON body.
- Success `200`:

```json
{"status":"ok"}
```

- Unhealthy `503`:

```json
{"status":"error"}
```

- Errors: 401/403 not applicable. 404 has no JSON body in the current code; PLANNED 404 body is `{"error":"not_found","message":"Resource not found"}`.
- Source: `DatabaseHealthSource.java:13-49`.

### GET `/api/health/ingestion` — IMPLEMENTED

- Caller: public. Since TASK 04 it reports status only; the counters are at `/api/admin/ingestion`.
- Request: no JSON body.
- Success `200` (`503` with `"status":"error"` when MongoDB or the schema is not ready):

```json
{"status":"ok","connected":true}
```

- `connected` is the MQTT receiver's connection state; `scripts/start-local-care.ps1` and the integration test wait on it.
- Source: `IngestionHealthSource.java`.

### GET `/api/admin/ingestion` — IMPLEMENTED

- Caller: `ADMIN` only (401 without a session, 403 `forbidden` for other roles). Not audited: it holds no patient data.
- Request: no JSON body.
- Success `200` (`Cache-Control: no-store`):

```json
{
  "connected": true,
  "received": 128,
  "saved": 120,
  "duplicate": 5,
  "rejected": 3,
  "storeFailed": 0,
  "unowned": 1,
  "ownershipConflict": 2,
  "outOfOrder": 0,
  "rejectedByReason": {"invalid_payload": 2, "unknown_device": 1},
  "auditWriteFailures": 0,
  "lastRejectionReason": "invalid_payload",
  "lastMessageAt": "2026-11-23T09:15:00Z"
}
```

- `auditWriteFailures`: audit events this API deployment could not write since it started (reads and refusals keep working when the audit trail is down; see [Audit trail](#audit-trail-task-04)).
- Source: `AdminIngestionResource.java`.

### POST `/iam/api/auth/login` — IMPLEMENTED

- Caller: public.
- Request JSON:

```json
{"email":"patient-001@example.test","password":"correct-horse"}
```

- Success `200`:

```json
{
  "userId": "patient-001",
  "role": "PATIENT",
  "csrfToken": "9f2c...redacted"
}
```

- Response also sets `Set-Cookie: SMARTCARE_SESSION=...; Path=/; HttpOnly; SameSite=Strict; Secure` (the `Secure` flag is profile-driven).
- Errors:

```json
{"error":"invalid_credentials","message":"Invalid credentials"}
```

```json
{"error":"too_many_attempts","message":"Too many login attempts"}
```

- `503 audit_unavailable`: the login was correct but its audit event could not be written, so no session was created (TASK 04). A wrong password still answers 401 when the audit trail is down.
- Older password hashes (fewer than 600,000 PBKDF2 iterations) are replaced on a successful login (TASK 04).
- 403 not applicable (public route; CSRF token is not required for login). 404 has no JSON body in the current code; PLANNED 404 body is `{"error":"not_found","message":"Resource not found"}`.
- Source: `AuthResource.java:17-47`, `AuthService.java:33-57`.

### POST `/iam/api/auth/logout` — IMPLEMENTED

- Caller: any authenticated role (patient, professional, admin). No role-specific restriction exists.
- Request: no JSON body. Requires `Cookie: SMARTCARE_SESSION=...` and `X-CSRF-Token: <session csrfToken>`.
- Success `204` with empty body and an expired session cookie.
- `503 audit_unavailable`: the logout event could not be written, so the session stays valid (TASK 04).
- Errors:

```json
{"error":"unauthorized","message":"Not authenticated"}
```

```json
{"error":"csrf_invalid","message":"Invalid or missing CSRF token"}
```

- 404 has no JSON body in the current code; PLANNED 404 body is `{"error":"not_found","message":"Resource not found"}`.
- Source: `AuthResource.java:49-66`, `SecurityFilter.java:41-54`.

### GET `/iam/api/session` — IMPLEMENTED

- Caller: any authenticated role (patient, professional, admin). No role-specific restriction exists.
- Request: no JSON body; requires the session cookie.
- Success `200`:

```json
{
  "userId": "pro-001",
  "role": "PROFESSIONAL",
  "csrfToken": "9f2c...redacted",
  "expiresAt": "2026-11-23T17:45:00Z"
}
```

- Errors:

```json
{"error":"unauthorized","message":"Not authenticated"}
```

- 403 is not enforced by this route; a CSRF token is not needed for `GET`. 404 has no JSON body in the current code; PLANNED 404 body is `{"error":"not_found","message":"Resource not found"}`.
- Source: `SessionResource.java:10-31`.

## Bounded lists, exports and alerts (TASK 04)

### Common query parameters — IMPLEMENTED

Every list of measurements, alerts and predictions is bounded (`PageQuery.java`, `Cursor.java`).

- `from`, `to`: ISO-8601 instants, converted to UTC, for example `2026-12-05T10:00:00Z`. The window is half-open, `from <= t < to`, and at most 7 days long (`400 window_too_large`).
- Measurements, exports and predictions always have a window: a missing `to` means now, a missing `from` means `to` minus 24 hours.
- Alerts have no window unless `from` or `to` is given; then the same defaults and the same 7-day maximum apply.
- `limit`: default 500, maximum 2000. A larger value is capped at 2000, not refused; zero, a negative number or text returns `400 invalid_limit`.
- `cursor`: the `nextCursor` of the previous page, sent back unchanged with the same `from`, `to` and `limit`. It is an opaque position (time and row ID), not a credential: the patient always comes from the session or the path, so a cursor cannot reach another patient's rows. A cursor that does not decode returns `400 invalid_cursor`.
- Order: newest first (time descending, then row ID), read in index order. Pages neither overlap nor skip a row.

Every list answers with the same shape (`Cache-Control: no-store`):

```json
{
  "measurements": [
    {
      "acquiredAtUtc": "2026-12-05T09:59:00Z",
      "heartRate": 75,
      "spo2": 98,
      "quality": "good",
      "reason": null,
      "deviceId": "sc-001",
      "source": "simulated"
    }
  ],
  "window": {"from": "2026-12-04T10:00:00Z", "to": "2026-12-05T10:00:00Z"},
  "nextCursor": "<opaque string, or null on the last page>"
}
```

`window` is `null` for an alert list without a window.

### GET `/api/me/measurements` — IMPLEMENTED

- Caller: `PATIENT` only. The subject is the session user; `patientId`, `userId` or `deviceId` in the query are ignored (checked by the authorization matrix).
- Query: `from`, `to`, `limit`, `cursor`.
- Success `200`: the list shape above with key `measurements`.
- Errors: `401 unauthorized`; `403 forbidden` ("Patient session required"); `400` window, limit and cursor codes; `503 measurements_unavailable`.
- Audited: 401 and 403 answers only (`measurements.read`).
- Source: `PatientMeasurementsResource.java`.

### GET `/api/patients/{patientId}/measurements` — IMPLEMENTED

- Caller: `PROFESSIONAL` assigned to `{patientId}`; otherwise `403 forbidden` ("This patient is outside your assigned workspace.").
- Query and success: as `/api/me/measurements`.
- Errors: `401`, `403`, the `400` codes, `503 care_unavailable`.
- Audited: every call (`measurements.read`, target patient `{patientId}`).
- Source: `CareResource.java`.

### GET `/api/me/measurements/export` and `/api/patients/{patientId}/measurements/export` — IMPLEMENTED

- Caller: the patient (own data), or a professional assigned to `{patientId}`.
- Query: `from` and `to` only, with the window rules above (default the last 24 hours, at most 7 days). There is no `limit` and no cursor: the whole window is exported.
- Success `200`: `text/csv; charset=utf-8`, `Content-Disposition: attachment; filename="smartcare-measurements.csv"`, `Cache-Control: no-store`. Rows are oldest first, read from MongoDB in pages of 1000 and streamed, so memory does not grow with the window (see the 50,000-row evidence in `docs/evidence/2026-12-bounded-reads-authz-audit/`). Lines end with CRLF; every cell is quoted; a cell that starts with `=`, `+`, `@` or `-` gets a leading `'` so a spreadsheet never runs it.

```csv
timestamp_utc,device_id,heart_rate_bpm,spo2_percent,quality,source
"2026-12-05T09:59:00Z","sc-001","75","98","good","simulated"
```

- Errors (JSON, before the first CSV byte): `400` window codes, `401`, `403`, `503 measurements_unavailable` (patient) or `503 care_unavailable` (professional). A database failure after the download has started ends the file early; the status was already sent.
- Audited: every call (`measurements.export`), including a patient exporting their own data.
- Source: `MeasurementCsv.java`, `PatientMeasurementsResource.java`, `CareResource.java`.

### GET `/api/me/alerts` and `/api/patients/{patientId}/alerts` — IMPLEMENTED

- Caller: the patient (own alerts), or a professional assigned to `{patientId}`.
- Query: `status`, `from`, `to`, `limit`, `cursor`.
  - `status=open`: every alert that is not acknowledged or not resolved (`acknowledgedAt` or `resolvedAt` is null), however old, newest first by `confirmedAt`, capped by `limit` with cursor paging. It takes no window (`400 invalid_window`). The `openAlerts` and `needsAcknowledgement` counts of `GET /api/patients` use the same condition, so the count and the open list cannot disagree.
  - `status=all` (the default): every alert, newest first, capped, with an optional window.
  - Any other value: `400 invalid_status`.
- Success `200`: the list shape above with key `alerts`, plus `"status":"open"` or `"status":"all"`. One alert:

```json
{
  "id": "alert-1",
  "deviceId": "sc-001",
  "bootId": "boot-1",
  "anomalyType": "LOW_SPO2",
  "source": "rule-detector",
  "status": "open",
  "confirmedAt": "2026-12-05T09:40:00Z",
  "startedAt": null,
  "resolvedAt": null,
  "acknowledgedAt": null
}
```

  `status` is `open` until the alert is resolved. A professional's rows also carry `note` once the alert is acknowledged.
- The PWAs show the open alerts first (`status=open`), then the history (`status=all`).
- Errors: `401`, `403`, the `400` codes, `503 care_unavailable`.
- Audited: the patient's 401 and 403 answers only; every professional call (`alerts.read`).
- Source: `CareResource.java`, `AlertRepository.java`.

### GET `/api/me/predictions` — IMPLEMENTED

- Caller: `PATIENT` only; the predictions of the devices the patient owns.
- Query: `from`, `to`, `limit`, `cursor`, with the measurement window rules; newest first by `createdAt`.
- Success `200`: `{"experimental": true, "mode": "shadow", "disclaimer": "...", "predictions": [...], "window": {...}, "nextCursor": ...}`.
- Errors: `401`, `403 forbidden`, the `400` codes, `503 predictions_unavailable`.
- Audited: 401 and 403 answers only (`predictions.read`).
- Source: `MyPredictionsResource.java`.

### GET `/api/patients` — IMPLEMENTED

- Caller: `PROFESSIONAL`; only the patients assigned to the caller.
- Success `200`: `{"patients": [{"id", "name", "devices": [{"deviceId", "simulationEnabled"}], "openAlerts", "needsAcknowledgement", "latest"}]}`, where `latest` is the newest measurement or `null`. Not paged: it grows with the assignment list.
- Audited: every call (`patients.list`).

### POST `/api/patients/{patientId}/alerts/{alertId}/acknowledgements` — IMPLEMENTED

- Caller: `PROFESSIONAL` assigned to `{patientId}`, with `X-CSRF-Token`.
- Request JSON: `{"note":"Reviewed; patient contacted."}`, 1 to 500 characters (`400 invalid_note`).
- Success `200`: the alert row with `acknowledgedAt` and `note`.
- Errors: `401`, `403 forbidden` or `csrf_invalid`, `404 not_found` when the alert does not belong to `{patientId}`, `503 audit_unavailable` when the audit event cannot be written (the alert is then not acknowledged), `503 care_unavailable`.
- Audited: every call (`alert.acknowledge`); an allowed acknowledgement is written before the change.

### Simulation routes — IMPLEMENTED

`GET /api/me/latest-simulation`, `GET /api/patients/{patientId}/latest-simulation`, `POST /api/patients/{patientId}/simulations` and `GET /api/patients/{patientId}/simulations/{id}` are unchanged by TASK 04 apart from the audit trail (`simulation.read`, `simulation.start`). A start writes its event once the service has accepted it and before the simulator runs; if that write fails the answer is `503 audit_unavailable` and nothing starts.

## Planned routes

For every PLANNED route below, `401`, `403` and `404` use the documented envelopes: 401 `{"error":"unauthorized","message":"Not authenticated"}`, 403 `{"error":"forbidden","message":"Forbidden"}` (or `csrf_invalid` on non-safe HTTP methods), 404 `{"error":"not_found","message":"Resource not found"}`. None of these routes exists in the Java source yet.

### GET `/api/me/device` — PLANNED

- Caller: patient only; device derived from the session subject.
- Request: no JSON body.
- Success `200`:

```json
{
  "deviceId": "sc-001",
  "fresh": true,
  "lastSeenAtUtc": "2026-11-23T09:15:00Z",
  "assignmentStatus": "assigned"
}
```

- Errors: 401 unauthorized; 403 forbidden; 404 not_found.

### GET `/api/patients/{id}` — PLANNED

- Caller: professional; assignment to `{id}` is required. Admin may see metadata only through `/api/admin/*`, not clinical detail here.
- Request: no JSON body.
- Success `200`:

```json
{
  "patientId": "patient-001",
  "displayName": "Patient A",
  "active": true,
  "assignedDevices": ["sc-001"]
}
```

- Errors: 401 unauthorized; 403 forbidden; 404 not_found (may mask an unassigned patient).

### GET `/api/alerts` — PLANNED

- Caller: professional; only alerts for assigned patients may be returned.
- Request: no JSON body; planned query parameters include `patientId` and `state`.
- Success `200`:

```json
{
  "alerts": [
    {
      "alertId": "al-123",
      "patientId": "patient-001",
      "state": "open",
      "severity": "high",
      "openedAtUtc": "2026-11-23T08:40:00Z"
    }
  ]
}
```

- Errors: 401 unauthorized; 403 forbidden; 404 not_found.

### GET `/api/admin/accounts` — PLANNED

- Caller: admin.
- Request: no JSON body.
- Success `200`:

```json
{
  "accounts": [
    {"userId": "patient-001", "role": "PATIENT", "active": true},
    {"userId": "pro-001", "role": "PROFESSIONAL", "active": true}
  ]
}
```

- Errors: 401 unauthorized; 403 forbidden; 404 not_found.

### POST `/api/admin/accounts` — PLANNED

- Caller: admin.
- Request JSON:

```json
{"userId":"nurse-002","role":"PROFESSIONAL","active":true,"password":"redacted"}
```

- Success `201` (never echo the password):

```json
{"userId":"nurse-002","role":"PROFESSIONAL","active":true}
```

- Errors: 401 unauthorized; 403 forbidden; 404 not_found. Non-safe method also requires `X-CSRF-Token`.

### PATCH `/api/admin/accounts/{id}` — PLANNED

- Caller: admin.
- Request JSON:

```json
{"role":"PROFESSIONAL","active":false}
```

- Success `200`:

```json
{"userId":"nurse-002","role":"PROFESSIONAL","active":false}
```

- Errors: 401 unauthorized; 403 forbidden; 404 not_found. Non-safe method also requires `X-CSRF-Token`.

### GET `/api/admin/assignments` — PLANNED

- Caller: admin.
- Request: no JSON body.
- Success `200`:

```json
{
  "assignments": [
    {"professionalId": "pro-001", "patientId": "patient-001"}
  ]
}
```

- Errors: 401 unauthorized; 403 forbidden; 404 not_found.

### POST `/api/admin/assignments` — PLANNED

- Caller: admin.
- Request JSON:

```json
{"professionalId":"pro-001","patientId":"patient-002"}
```

- Success `201`:

```json
{"professionalId":"pro-001","patientId":"patient-002","active":true}
```

- Errors: 401 unauthorized; 403 forbidden; 404 not_found. Non-safe method also requires `X-CSRF-Token`.

### DELETE `/api/admin/assignments/{professionalId}/{patientId}` — PLANNED

- Caller: admin.
- Request: no JSON body.
- Success `204` with empty body; related access grants must be revoked server-side.
- Errors (JSON): 401 unauthorized; 403 forbidden; 404 not_found. Non-safe method also requires `X-CSRF-Token`.

### GET `/api/admin/devices` — PLANNED

- Caller: admin; metadata only.
- Request: no JSON body.
- Success `200`:

```json
{
  "devices": [
    {"deviceId":"sc-001","patientId":"patient-001","status":"active"}
  ]
}
```

- Errors: 401 unauthorized; 403 forbidden; 404 not_found.

### POST `/api/admin/devices` — PLANNED

- Caller: admin.
- Request JSON:

```json
{"deviceId":"sc-002","secret":"redacted"}
```

- Success `201` (never echo the secret):

```json
{"deviceId":"sc-002","status":"registered"}
```

- Errors: 401 unauthorized; 403 forbidden; 404 not_found. Non-safe method also requires `X-CSRF-Token`.

### PATCH `/api/admin/devices/{id}/assignment` — PLANNED

- Caller: admin.
- Request JSON:

```json
{"patientId":"patient-002"}
```

- Success `200`:

```json
{
  "deviceId": "sc-001",
  "patientId": "patient-002",
  "assignmentHistory": [
    {"patientId": "patient-001", "fromUtc": "2026-11-01T00:00:00Z", "toUtc": "2026-11-23T09:30:00Z"},
    {"patientId": "patient-002", "fromUtc": "2026-11-23T09:30:00Z", "toUtc": null}
  ]
}
```

- Errors: 401 unauthorized; 403 forbidden; 404 not_found. Non-safe method also requires `X-CSRF-Token`.

### POST `/api/admin/devices/{id}/revocation` — PLANNED

- Caller: admin.
- Request JSON:

```json
{"reason":"device lost"}
```

- Success `200`:

```json
{"deviceId":"sc-001","revokedAtUtc":"2026-11-23T09:40:00Z","reason":"device lost"}
```

- Errors: 401 unauthorized; 403 forbidden; 404 not_found. Non-safe method also requires `X-CSRF-Token`.

### GET `/api/admin/services` — PLANNED

- Caller: admin.
- Request: no JSON body.
- Success `200`:

```json
{
  "services": [
    {"name":"ingestion","status":"ok","lastCheckedAtUtc":"2026-11-23T09:45:00Z"},
    {"name":"database","status":"ok","lastCheckedAtUtc":"2026-11-23T09:45:00Z"}
  ]
}
```

- Errors: 401 unauthorized; 403 forbidden; 404 not_found.

### GET `/api/admin/model` — PLANNED

- Caller: admin. Availability, version and mode only; no physiological data.
- Request: no JSON body.
- Success `200`:

```json
{"model":{"available":true,"version":"1.0.0","mode":"rules"}}
```

- Errors: 401 unauthorized; 403 forbidden; 404 not_found.

### WebSocket `/api/events` — PLANNED

- Caller: patient (own subject only), professional (assigned patients only), admin (metadata channels only). Authorization must be checked at handshake and again on every subscribe.
- Request JSON (first client frame):

```json
{"type":"subscribe","channels":["measurements","alerts"],"patientId":"patient-001"}
```

- Success JSON (server frames):

```json
{"type":"subscribed","subscriptionId":"sub-1","channels":["measurements","alerts"]}
```

```json
{
  "type": "measurement",
  "patientId": "patient-001",
  "measurement": {
    "acquiredAtUtc": "2026-11-23T09:50:00Z",
    "heartRate": 74,
    "spo2": 97,
    "quality": "good",
    "reason": null,
    "deviceId": "sc-001",
    "source": "simulated"
  }
}
```

- Errors: during the HTTP handshake, 401 `{"error":"unauthorized","message":"Not authenticated"}`, 403 `{"error":"forbidden","message":"Forbidden"}` and 404 `{"error":"not_found","message":"Resource not found"}` use the common envelopes. After upgrade, failures are JSON frames:

```json
{"type":"error","error":"forbidden","message":"Forbidden"}
```

## Optional Web Push backend (TASK 07B)

All paths below are relative to `/smartcare/api`. All four require the existing IAM session
cookie; both writes require `X-CSRF-Token`. Identity is taken only from the verified session,
for any authenticated account role. Without either VAPID key they answer 404 after authentication;
anonymous/expired sessions still answer 401 and invalid write CSRF still answers 403.

| Method | Path | Success | Body / behavior |
| --- | --- | --- | --- |
| GET | `/push/public-key` | 200 | `{"publicKey":"<unpadded base64url P-256 public point>"}` |
| POST | `/me/push-subscriptions` | 200 | Input `{"endpoint":"<HTTPS push URI>","keys":{"p256dh":"<public point>","auth":"<16-byte secret>"}}`; returns metadata below. A supplied userId is ignored. |
| GET | `/me/push-subscriptions` | 200 | `{"subscriptions":[<metadata>]}` for the caller only, at most 10. |
| DELETE | `/me/push-subscriptions/{id}` | 204 | Deletes only the caller's subscription; missing, malformed or another owner's ID returns 404. |

Metadata is `{"id":"<opaque UUID>","createdAt":"<UTC instant>","lastSuccessAt":null}`;
lastSuccessAt becomes a UTC instant after a successful send. Every response is no-store.
Endpoint, p256dh, auth, userId and User-Agent are not returned. User-Agent is stored server-side
as printable ASCII capped at 160 characters. Re-registering an endpoint updates/transfers it
to the caller, retaining the ID and resetting metadata when ownership changes. Registration
that would exceed 10 subscriptions, including a transfer, returns 409 `subscription_limit`.
Invalid endpoints/keys/JSON return 400 `invalid_request`. Storage errors return 503
`push_unavailable`; write-ahead audit failure returns 503 `audit_unavailable` without mutation.

Only HTTPS on default port/443 and configured hosts is accepted. Defaults:
`fcm.googleapis.com`, `updates.push.services.mozilla.com`, `web.push.apple.com`,
`*.notify.windows.com`. IP literals, unknown hosts, credentials and fragments are rejected.
Wildcard matching is on hostname boundaries and does not include the suffix's apex.
No redirect is followed. Override via a comma-separated `PUSH_ENDPOINT_ALLOWLIST`.
An empty override uses those defaults. All four deployment variables are optional and
empty in the example; `VAPID_SUBJECT` must be a monitored team contact supplied by the
deployment owner when enabling push. Keys are unpadded base64url P-256 public point
(65 bytes) and private scalar (32 bytes). See [deployment notes](../../deploy/README.md)
for generation and rotation. Rotation requires browser re-subscription with the new public
key; existing subscriptions are not migrated automatically.

New first-insert confirmed rule alerts offer only their UUID to a 1,000-entry in-memory queue.
One managed worker resolves active recipients at send time. Ciphertext contains exactly
`{"alertId":"<event UUID>"}`, using RFC 8291 and VAPID (RFC 8292), TTL 3600, Urgency high.
Replays, resolution and ML predictions enqueue nothing. Delivery is best-effort, with at most
three attempts. ADMIN-only `/admin/ingestion` includes `push_sent`, `push_expired`, `push_failed`
and `push_dropped`. Details and Task 03 integration requirements: [ADR-0016](../decisions/ADR-0016-web-push.md).
Outbound HTTPS uses normal certificate/hostname validation. Restart and queue overflow can
lose pending pushes while the persisted alert remains available. There is no durable outbox.
Public-service and real-device delivery remain **UNVERIFIED**; CI's isolated HTTPS fixture
is not physical-device evidence.

Audited actions are `push.subscribe` and `push.unsubscribe`, including worker expiry removal.
They target the opaque subscription ID only; endpoint/keys/auth are excluded. Successful writes
use write-ahead audit; response filtering records failures/refusals with no raw path ID.

## Audit trail (TASK 04)

Both WARs write to the `audit_events` collection, insert only, each through its one `AuditTrail` class. The full design is in [ADR-0015](../decisions/ADR-0015-bounded-reads-and-audit-trail.md).

- Fields: `_id` (UUID), `at`, `requestId`, `service` (`api` or `iam`), `actor` (`userId`, `role`; both null for an anonymous caller), `client`, `action`, `target` (`type`, `id`, `patientId`), `outcome` (`allowed` below 400, `denied` for 4xx, `error` for 5xx) and `status`. The collection's validator refuses any other field.
- Never stored: measurement values, acknowledgement notes, emails, passwords, cookies, session IDs, CSRF tokens and the service token.
- API actions: `patients.list`, `measurements.read`, `measurements.export`, `alerts.read`, `alert.acknowledge`, `simulation.read`, `simulation.start`, `devices.read`, `predictions.read`.
- IAM actions: `auth.signup`, `auth.login.success`, `auth.login.failure`, `auth.login.throttled`, `auth.logout`. A failed login names the account only when the email matched one; the email itself is never stored.
- One request writes one event. The request ID links it to the response header and the log lines.
- Failure policy: a state change (acknowledgement, simulation start, signup, successful login, logout) writes its event first; if that write fails, the answer is `503 audit_unavailable` and nothing changes. A read or a refusal answers as usual when its event cannot be written. The failure is logged as a WARNING and, for the API, counted in `auditWriteFailures` of `/api/admin/ingestion`.
- Retention: not decided; left to the team (ADR-0015).

## Experimental ML routes

These paths are relative to `/smartcare/api`. Each response uses `Cache-Control: no-store`.

| Route | Access | Result |
| --- | --- | --- |
| `GET /me/predictions` | Patient session | The caller's own prediction history. |
| `GET /patients/{patientId}/predictions` | Professional currently assigned to that patient | The patient's prediction history. Assignment is checked server-side and audited. |
| `GET /ml/model-status` | Active IAM session | `available`, `experimental` and, when ready, `modelVersion`. The private inference endpoint uses a bounded timeout and a ten-second cache. |

History accepts bounded `from`, `to`, `limit` and `cursor` parameters. Rows include the window timestamps, score, threshold, experimental flag and nullable model version/checksum. Predictions always carry `clinicalAlert: false`.
