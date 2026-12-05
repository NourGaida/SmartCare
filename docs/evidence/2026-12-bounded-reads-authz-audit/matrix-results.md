# TASK 04 authorization matrix results

Source: CI run [47545218341](https://github.com/NourGaida/SmartCare/actions/runs/47545218341), job `java`, commit `5788f0c` (the last code commit of PR #22; later commits change docs only). The lines are copied unchanged from the job log, without the timestamp prefix. The matrix runs against MongoDB 8 in CI; on the development laptop these tests are CI-ONLY because MongoDB is not running there.

Each line is: route | case | expected status | status received | audit events written under the request's ID | result. `A` and `B` are two patients, `P` a professional assigned to A only, `Q` a professional with no assignment. The audit count is checked against the route's row: 0 for public and admin routes, 1 for every call on professional and state-changing routes, and 1 only for a 401 or 403 on a patient's own routes. The event's action, status, actor and target patient are checked too, then every stored event is checked for extra fields, measurement values, notes, session IDs and CSRF tokens.

## Summary

```text
TASK04-MATRIX-SUMMARY iam routes=7 cases=27 failures=0 auditEvents=12
TASK04-MATRIX-SUMMARY api routes=18 cases=134 failures=0 auditEvents=111
```

## API WAR (134 cases)

```text
TASK04-MATRIX | GET health | anonymous | expected 200 | got 200 | audit events 0 | pass
TASK04-MATRIX | GET health/database | anonymous | expected 200 | got 200 | audit events 0 | pass
TASK04-MATRIX | GET health/ingestion | anonymous | expected 200 | got 200 | audit events 0 | pass
TASK04-MATRIX | GET admin/ingestion | anonymous | expected 401 | got 401 | audit events 0 | pass
TASK04-MATRIX | GET admin/ingestion | expired session | expected 401 | got 401 | audit events 0 | pass
TASK04-MATRIX | GET admin/ingestion | patient A (wrong role) | expected 403 | got 403 | audit events 0 | pass
TASK04-MATRIX | GET admin/ingestion | professional P (wrong role) | expected 403 | got 403 | audit events 0 | pass
TASK04-MATRIX | GET admin/ingestion | admin | expected 200 | got 200 | audit events 0 | pass
TASK04-MATRIX | GET patients | anonymous | expected 401 | got 401 | audit events 1 | pass
TASK04-MATRIX | GET patients | expired session | expected 401 | got 401 | audit events 1 | pass
TASK04-MATRIX | GET patients | patient A (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET patients | admin (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET patients | professional P | expected 200 | got 200 | audit events 1 | pass
TASK04-MATRIX | GET patients | professional Q, nobody assigned | expected 200 | got 200 | audit events 1 | pass
TASK04-MATRIX | GET patients | professional P, assignment removed | expected 200 | got 200 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/measurements | anonymous | expected 401 | got 401 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/measurements | expired session | expected 401 | got 401 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/measurements | patient A on A's data (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/measurements | patient A on B's data | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/measurements | admin (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/measurements | professional P on A's data | expected 200 | got 200 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/measurements | professional P on B's data | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/measurements | professional Q on A's data | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/measurements | professional P, assignment removed | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/measurements/export | anonymous | expected 401 | got 401 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/measurements/export | expired session | expected 401 | got 401 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/measurements/export | patient A on A's data (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/measurements/export | patient A on B's data | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/measurements/export | admin (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/measurements/export | professional P on A's data | expected 200 | got 200 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/measurements/export | professional P on B's data | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/measurements/export | professional Q on A's data | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/measurements/export | professional P, assignment removed | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/alerts | anonymous | expected 401 | got 401 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/alerts | expired session | expected 401 | got 401 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/alerts | patient A on A's data (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/alerts | patient A on B's data | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/alerts | admin (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/alerts | professional P on A's data | expected 200 | got 200 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/alerts | professional P on B's data | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/alerts | professional Q on A's data | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/alerts | professional P, assignment removed | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/latest-simulation | anonymous | expected 401 | got 401 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/latest-simulation | expired session | expected 401 | got 401 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/latest-simulation | patient A on A's data (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/latest-simulation | patient A on B's data | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/latest-simulation | admin (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/latest-simulation | professional P on A's data | expected 200 | got 200 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/latest-simulation | professional P on B's data | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/latest-simulation | professional Q on A's data | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/latest-simulation | P, B's device in the query under A's path | expected 200 | got 200 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/latest-simulation | professional P, assignment removed | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/simulations/{id} | anonymous | expected 401 | got 401 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/simulations/{id} | expired session | expected 401 | got 401 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/simulations/{id} | patient A on A's data (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/simulations/{id} | patient A on B's data | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/simulations/{id} | admin (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/simulations/{id} | professional P on A's data | expected 200 | got 200 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/simulations/{id} | professional P on B's data | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/simulations/{id} | professional Q on A's data | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/simulations/{id} | P, B's run under A's path | expected 404 | got 404 | audit events 1 | pass
TASK04-MATRIX | GET patients/{patientId}/simulations/{id} | professional P, assignment removed | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | POST patients/{patientId}/alerts/{alertId}/acknowledgements | anonymous | expected 401 | got 401 | audit events 1 | pass
TASK04-MATRIX | POST patients/{patientId}/alerts/{alertId}/acknowledgements | expired session | expected 401 | got 401 | audit events 1 | pass
TASK04-MATRIX | POST patients/{patientId}/alerts/{alertId}/acknowledgements | patient A on A's data (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | POST patients/{patientId}/alerts/{alertId}/acknowledgements | patient A on B's data | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | POST patients/{patientId}/alerts/{alertId}/acknowledgements | admin (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | POST patients/{patientId}/alerts/{alertId}/acknowledgements | professional P on A's data | expected 200 | got 200 | audit events 1 | pass
TASK04-MATRIX | POST patients/{patientId}/alerts/{alertId}/acknowledgements | professional P on B's data | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | POST patients/{patientId}/alerts/{alertId}/acknowledgements | professional Q on A's data | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | POST patients/{patientId}/alerts/{alertId}/acknowledgements | professional P, no CSRF header | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | POST patients/{patientId}/alerts/{alertId}/acknowledgements | professional P, Q's CSRF token | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | POST patients/{patientId}/alerts/{alertId}/acknowledgements | P, B's alert under A's path | expected 404 | got 404 | audit events 1 | pass
TASK04-MATRIX | POST patients/{patientId}/alerts/{alertId}/acknowledgements | professional P, assignment removed | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | POST patients/{patientId}/simulations | anonymous | expected 401 | got 401 | audit events 1 | pass
TASK04-MATRIX | POST patients/{patientId}/simulations | expired session | expected 401 | got 401 | audit events 1 | pass
TASK04-MATRIX | POST patients/{patientId}/simulations | patient A on A's data (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | POST patients/{patientId}/simulations | patient A on B's data | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | POST patients/{patientId}/simulations | admin (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | POST patients/{patientId}/simulations | professional P on A's data | expected 202 | got 202 | audit events 1 | pass
TASK04-MATRIX | POST patients/{patientId}/simulations | professional P on B's data | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | POST patients/{patientId}/simulations | professional Q on A's data | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | POST patients/{patientId}/simulations | professional P, no CSRF header | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | POST patients/{patientId}/simulations | professional P, Q's CSRF token | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | POST patients/{patientId}/simulations | P, B's device in the body under A's path | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | POST patients/{patientId}/simulations | professional P, assignment removed | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET me/alerts | anonymous | expected 401 | got 401 | audit events 1 | pass
TASK04-MATRIX | GET me/alerts | expired session | expected 401 | got 401 | audit events 1 | pass
TASK04-MATRIX | GET me/alerts | professional P (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET me/alerts | professional Q (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET me/alerts | admin (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET me/alerts | patient A, own data | expected 200 | got 200 | audit events 0 | pass
TASK04-MATRIX | GET me/alerts | patient B, own data | expected 200 | got 200 | audit events 0 | pass
TASK04-MATRIX | GET me/alerts | patient A, B's identifiers in the query | expected 200 | got 200 | audit events 0 | pass
TASK04-MATRIX | GET me/devices | anonymous | expected 401 | got 401 | audit events 1 | pass
TASK04-MATRIX | GET me/devices | expired session | expected 401 | got 401 | audit events 1 | pass
TASK04-MATRIX | GET me/devices | professional P (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET me/devices | professional Q (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET me/devices | admin (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET me/devices | patient A, own data | expected 200 | got 200 | audit events 0 | pass
TASK04-MATRIX | GET me/devices | patient B, own data | expected 200 | got 200 | audit events 0 | pass
TASK04-MATRIX | GET me/devices | patient A, B's identifiers in the query | expected 200 | got 200 | audit events 0 | pass
TASK04-MATRIX | GET me/latest-simulation | anonymous | expected 401 | got 401 | audit events 1 | pass
TASK04-MATRIX | GET me/latest-simulation | expired session | expected 401 | got 401 | audit events 1 | pass
TASK04-MATRIX | GET me/latest-simulation | professional P (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET me/latest-simulation | professional Q (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET me/latest-simulation | admin (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET me/latest-simulation | patient A, own data | expected 200 | got 200 | audit events 0 | pass
TASK04-MATRIX | GET me/latest-simulation | patient B, own data | expected 200 | got 200 | audit events 0 | pass
TASK04-MATRIX | GET me/latest-simulation | patient A, B's identifiers in the query | expected 200 | got 200 | audit events 0 | pass
TASK04-MATRIX | GET me/measurements | anonymous | expected 401 | got 401 | audit events 1 | pass
TASK04-MATRIX | GET me/measurements | expired session | expected 401 | got 401 | audit events 1 | pass
TASK04-MATRIX | GET me/measurements | professional P (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET me/measurements | professional Q (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET me/measurements | admin (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET me/measurements | patient A, own data | expected 200 | got 200 | audit events 0 | pass
TASK04-MATRIX | GET me/measurements | patient B, own data | expected 200 | got 200 | audit events 0 | pass
TASK04-MATRIX | GET me/measurements | patient A, B's identifiers in the query | expected 200 | got 200 | audit events 0 | pass
TASK04-MATRIX | GET me/measurements/export | anonymous | expected 401 | got 401 | audit events 1 | pass
TASK04-MATRIX | GET me/measurements/export | expired session | expected 401 | got 401 | audit events 1 | pass
TASK04-MATRIX | GET me/measurements/export | professional P (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET me/measurements/export | professional Q (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET me/measurements/export | admin (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET me/measurements/export | patient A, own data | expected 200 | got 200 | audit events 1 | pass
TASK04-MATRIX | GET me/measurements/export | patient B, own data | expected 200 | got 200 | audit events 1 | pass
TASK04-MATRIX | GET me/measurements/export | patient A, B's identifiers in the query | expected 200 | got 200 | audit events 1 | pass
TASK04-MATRIX | GET me/predictions | anonymous | expected 401 | got 401 | audit events 1 | pass
TASK04-MATRIX | GET me/predictions | expired session | expected 401 | got 401 | audit events 1 | pass
TASK04-MATRIX | GET me/predictions | professional P (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET me/predictions | professional Q (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET me/predictions | admin (wrong role) | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | GET me/predictions | patient A, own data | expected 200 | got 200 | audit events 0 | pass
TASK04-MATRIX | GET me/predictions | patient B, own data | expected 200 | got 200 | audit events 0 | pass
TASK04-MATRIX | GET me/predictions | patient A, B's identifiers in the query | expected 200 | got 200 | audit events 0 | pass
```

## IAM WAR (27 cases)

```text
TASK04-MATRIX | iam POST auth/signup | anonymous, new patient | expected 201 | got 201 | audit events 1 | pass
TASK04-MATRIX | iam POST auth/signup | anonymous, body asks for ADMIN and B's userId | expected 201 | got 201 | audit events 1 | pass
TASK04-MATRIX | iam POST auth/signup | anonymous, A's email already registered | expected 409 | got 409 | audit events 1 | pass
TASK04-MATRIX | iam POST auth/signup | anonymous, body is not JSON | expected 400 | got 400 | audit events 1 | pass
TASK04-MATRIX | iam POST auth/login | A's email, wrong password | expected 401 | got 401 | audit events 1 | pass
TASK04-MATRIX | iam POST auth/login | A's credentials | expected 200 | got 200 | audit events 1 | pass
TASK04-MATRIX | iam POST auth/login | A's credentials, body asks for B's userId and ADMIN | expected 200 | got 200 | audit events 1 | pass
TASK04-MATRIX | iam GET session | anonymous | expected 401 | got 401 | audit events 0 | pass
TASK04-MATRIX | iam GET session | unknown session | expected 401 | got 401 | audit events 0 | pass
TASK04-MATRIX | iam GET session | patient A | expected 200 | got 200 | audit events 0 | pass
TASK04-MATRIX | iam GET session | patient B | expected 200 | got 200 | audit events 0 | pass
TASK04-MATRIX | iam POST internal/sessions/introspect | anonymous, no service token | expected 401 | got 401 | audit events 0 | pass
TASK04-MATRIX | iam POST internal/sessions/introspect | wrong service token | expected 401 | got 401 | audit events 0 | pass
TASK04-MATRIX | iam POST internal/sessions/introspect | A's session cookie, no service token | expected 401 | got 401 | audit events 0 | pass
TASK04-MATRIX | iam POST internal/sessions/introspect | service token from a non-loopback address | expected 404 | got 404 | audit events 0 | pass
TASK04-MATRIX | iam POST internal/sessions/introspect | service token, A's session | expected 200 | got 200 | audit events 0 | pass
TASK04-MATRIX | iam POST internal/sessions/introspect | service token, unknown session | expected 200 | got 200 | audit events 0 | pass
TASK04-MATRIX | iam GET health | anonymous | expected 200 | got 200 | audit events 0 | pass
TASK04-MATRIX | iam GET health/ready | anonymous | expected 200 | got 200 | audit events 0 | pass
TASK04-MATRIX | iam POST auth/logout | anonymous | expected 401 | got 401 | audit events 1 | pass
TASK04-MATRIX | iam POST auth/logout | unknown session | expected 401 | got 401 | audit events 1 | pass
TASK04-MATRIX | iam POST auth/logout | A's session, no CSRF header | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | iam POST auth/logout | A's session, B's CSRF token | expected 403 | got 403 | audit events 1 | pass
TASK04-MATRIX | iam POST auth/logout | A's session, its own CSRF token | expected 204 | got 204 | audit events 1 | pass
TASK04-MATRIX | iam GET session | after logout, the ended session | expected 401 | got 401 | audit events 0 | pass
TASK04-MATRIX | iam GET session | after logout, A's other session | expected 200 | got 200 | audit events 0 | pass
TASK04-MATRIX | iam GET session | after logout, B's session | expected 200 | got 200 | audit events 0 | pass
```

Besides the matrix, each class has a failure-policy test that runs in the same job: `anAuditFailureFailsAStateChangeButNotARead` (API) and `anAuditFailureFailsSignupLoginAndLogoutButNotARefusal` (IAM). Each test class reports 2 tests run, 0 skipped.
