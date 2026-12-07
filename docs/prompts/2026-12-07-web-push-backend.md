Implement the backend for SmartCare Task 07B using the Step 1 findings. First inspect the current diff and affected callers. Create or reuse feat/web-push from the current main baseline without discarding local work. Follow the repo instructions from Step 1. Put new push logic in com.smartcare.api.push inside the API WAR.

1. Read VAPID_PUBLIC_KEY, VAPID_PRIVATE_KEY, VAPID_SUBJECT, and PUSH_ENDPOINT_ALLOWLIST. When a VAPID key is missing, push routes return 404 and no alert is queued. Existing ingestion must still work.

2. Add push_subscriptions through the existing schema initializer. Store userId, endpoint, p256dh, auth, createdAt, lastSuccessAt, and a short userAgent. Add a unique index on endpoint and an index on userId. Under /smartcare/api implement:
  GET /push/public-key
  POST /me/push-subscriptions
  GET /me/push-subscriptions
  DELETE /me/push-subscriptions/{id}
  Authenticate all four routes and enforce existing CSRF protection on writes. Take identity only from the session. Re-registering an endpoint updates it for the current user. Enforce 10 subscriptions per user, including on reassignment. Return an opaque subscription ID the PWA can use to disable push. List only the user's own safe metadata. Deleting another user's subscription returns 404. Audit push.subscribe and push.unsubscribe using the existing write-ahead pattern and the subscription ID only. Keep endpoints, p256dh, and auth out of responses, logs, and audit events.

3. Accept only HTTPS endpoints on the configured host allowlist. Defaults are fcm.googleapis.com, updates.push.services.mozilla.com, web.push.apple.com, and *.notify.windows.com. Reject IP literals and unknown hosts with 400. Use hostname-aware matching and do not follow redirects.

4. Keep the alert integration minimal. Use the actual MongoDB upsert result to enqueue the alert ID only when SUSTAINED_ANOMALY_CONFIRMED first inserts an alert. A replay, ANOMALY_RESOLVED, or an ML prediction must enqueue nothing. Use a nonblocking offer to a bounded queue of 1,000. On overflow, count push_dropped. Run one worker with WildFly ManagedExecutorService. Keep recipient queries, encryption, HTTP, and retries off the MQTT callback thread.

5. At send time, load the alert and find the active patient and currently assigned active professionals using the verified repository paths. Send once per eligible subscription. Encrypt exactly {"alertId":"<event UUID>"} using RFC 8291 and sign with VAPID under RFC 8292. Use the agreed JDK-only design. Send TTL 3600, Urgency high, and a valid Topic derived from the alert ID. On 201 update lastSuccessAt and push_sent. On 404/410 remove the expired subscription and count push_expired. On 429/5xx honor Retry-After and back off, with three total attempts. Count terminal failures in push_failed. Expose all four counters behind ADMIN.

6. Add and run focused Java tests for disabled mode, ownership and reassignment, the cap, endpoint validation, audit privacy, first insertion versus replay, ML and resolution exclusions, unassignment before dispatch, inactive accounts, exact payload bytes, response handling, and nonblocking queue overflow. Verify JDK encryption against RFC 8291 Appendix A byte for byte.

Implement and test the changes. Report files changed, commands and results, and any unresolved repository dependency. Stop before frontend work.
