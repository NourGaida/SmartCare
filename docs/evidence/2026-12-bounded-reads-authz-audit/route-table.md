# TASK 04 Phase A: route table and frontend calls

Audit of `main` at `caa5640` (2026-12-05), before any TASK 04 change. Sources: the JAX-RS
annotations in `middleware/api` and `middleware/iam`, and the PWA modules in `frontends/`.

## 1. JAX-RS routes before TASK 04

API WAR, base `/smartcare/api`. `assigned` means: role `PROFESSIONAL`, an `assignments` row
for (professional, patient), and an active `PATIENT` user with that ID (`CareResource.assigned`).

| # | Method | Path | Roles allowed | Identifier taken | List | Bound before TASK 04 |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | GET | `/health` | public | none | no | n/a |
| 2 | GET | `/health/database` | public | none | no | n/a |
| 3 | GET | `/health/ingestion` | public (traffic and rejection counters) | none | no | n/a |
| 4 | GET | `/patients` | PROFESSIONAL | none (session user) | yes, assigned patients with their latest reading | none (size of the assignment list) |
| 5 | GET | `/patients/{patientId}/measurements` | assigned | patient | yes | **none** (`MeasurementRepository.findByPatientId`) |
| 6 | GET | `/patients/{patientId}/alerts` | assigned | patient | yes | **none** (`AlertRepository.forPatient`) |
| 7 | GET | `/me/alerts` | PATIENT | none (session user) | yes | **none** |
| 8 | GET | `/me/latest-simulation` | PATIENT | none | no (one run and its readings) | one run, at most 37 readings |
| 9 | GET | `/patients/{patientId}/latest-simulation?deviceId=` | assigned | patient, device (query) | no | one run, at most 37 readings |
| 10 | GET | `/me/devices` | PATIENT | none | yes | none (devices currently owned) |
| 11 | POST | `/patients/{patientId}/alerts/{alertId}/acknowledgements` | assigned + CSRF | patient, alert | no | n/a |
| 12 | POST | `/patients/{patientId}/simulations` | assigned + CSRF | patient, device (body) | no | n/a |
| 13 | GET | `/patients/{patientId}/simulations/{id}` | assigned | patient, simulation | no | one run, at most 37 readings |
| 14 | GET | `/me/measurements` | PATIENT | none | yes | **none** (`findByPatientId`) |
| 15 | GET | `/me/predictions?limit=` | PATIENT | none | yes | cap: default 100, max 500 |

IAM WAR, base `/iam/api`.

| # | Method | Path | Roles allowed | Identifier taken | List | Bound |
| --- | --- | --- | --- | --- | --- | --- |
| 16 | POST | `/auth/signup` | public | none | no | n/a |
| 17 | POST | `/auth/login` | public, throttled per e-mail and per IP | none | no | n/a |
| 18 | POST | `/auth/logout` | session cookie + CSRF | none | no | n/a |
| 19 | GET | `/health` | public | none | no | n/a |
| 20 | GET | `/health/ready` | public | none | no | n/a |
| 21 | POST | `/internal/sessions/introspect` | service token, loopback only | session (body) | no | n/a |
| 22 | GET | `/session` | session cookie | none | no | n/a |

Findings re-checked against the code:

- Confirmed: routes 5, 6, 7 and 14 load every matching row into memory. `findByPatientId`
  sorts ascending with no limit; `forPatient` sorts by `confirmedAt` descending with no limit.
- Confirmed: object-level authorization is in `CareResource.assigned()`; `/me/*` routes use the
  session user only; `AlertRepository.acknowledge` filters on alert ID and patient ID.
- Confirmed: no audit trail exists. PBKDF2 uses 210,000 iterations, and the hash stores its count.
- Confirmed: `/health/ingestion` is in `SecurityFilter.PUBLIC_GET_PATHS` and returns every
  counter; `release-smoke` reads it anonymously.
- **Not as described:** no frontend code calls `api/patients/{id}/measurements/export`. The URL
  appears in `frontends/tests/frontend.test.mjs` only as a sample in the "service worker must
  not cache API requests" test. Both PWAs build their CSV in the browser
  (`shared/domain.mjs` `readingsCSV`).
- Also unbounded but small: route 4 grows with the assignment list, route 10 with owned devices,
  and the simulation routes with the run length (fixed scenarios, at most 37 readings). Kept as
  they are and listed in the matrix.

## 2. Frontend calls before TASK 04

| Screen | Module | Calls | Needs |
| --- | --- | --- | --- |
| Patient: dashboard | `frontoffice/server-history.mjs` | `me/alerts` and `me/latest-simulation`, every second | open alerts, latest run |
| Patient: alerts | `frontoffice/server-history.mjs` | `me/alerts`, every second | open alerts, then history |
| Patient: history ("Tout l'historique") | `frontoffice/history.mjs`, `measurements-adapter.mjs` | `me/measurements` once, then filters 15 min / 1 h / today / all in the browser | a time window, paging, export |
| Patient: CSV export | `frontoffice/history.mjs` | none: CSV built in the browser from the loaded rows | export of a window |
| Patient: devices | `frontoffice/server-history.mjs` | `me/devices` | device list |
| Professional: assigned patients | `backoffice/server-care.mjs` | `patients` | latest value, count of alerts to acknowledge |
| Professional: patient detail | `backoffice/server-care.mjs` | `patients/{id}/measurements` once (shows the last 60), then `patients/{id}/alerts` and `patients/{id}/latest-simulation` every second | latest window, open alerts first, acknowledgement, export |
| Professional: simulation | `backoffice/server-care.mjs` | `patients`, `POST patients/{id}/simulations`, then alerts and latest simulation every second | live run, alerts |
| Both: sign-in | `shared/server-auth.mjs` | `/iam/api/auth/login`, `/session`, `/auth/logout`, `/auth/signup` | session |

No back-office screen reads `/health/ingestion`. `scripts/start-local-care.ps1` and
`frontends/tests/integration/connected-care.test.mjs` read only its `connected` field.

## 3. Design adopted

The task defaults were adopted with these decisions, recorded in
[ADR-0015](../../decisions/ADR-0015-bounded-reads-and-audit-trail.md):

- Measurements and predictions: `from`/`to` (ISO-8601 UTC), default window the last 24 h,
  `400 window_too_large` over 7 days, `limit` default 500 and max 2000 (larger values are
  capped), an opaque `cursor`, newest first, `nextCursor` in the response.
- Alerts (user decision, 2026-12-05): no default window. Newest first, capped by `limit`, cursor
  paging; `from`/`to` optional with the same 7-day maximum. `status=open` returns every
  unacknowledged or unresolved alert with no time window. The card counts and the open list use
  the same query condition.
- Indexes: `{patientId, acquiredAt: -1, _id: -1}`, `{patientId, confirmedAt: -1, _id: -1}`
  and `{assignmentId, createdAt: -1, _id: -1}` replace their two-field prefixes, so a page is
  read in index order with no in-memory sort.
- Export: `GET /me/measurements/export` and `GET /patients/{id}/measurements/export`, CSV with
  the browser export's columns, streamed in pages of 1000 rows, window of at most 7 days, audited.
- `/health/ingestion` stays public with `status` and `connected` only (the local start script
  and the integration test wait on `connected`); the counters move to `GET /admin/ingestion`,
  role `ADMIN`.
- The route matrix discovers routes by reflection over the compiled classes of each WAR; a
  route that is missing from the matrix fails the build.
