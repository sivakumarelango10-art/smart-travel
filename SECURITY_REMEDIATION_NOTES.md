# SmartTravel security remediation notes

## Scope and verification status

This is a targeted security remediation branch, not a certification that the full application is vulnerability-free. The review concentrated on authentication/session handling, CORS, WebSocket authorization, payment creation/verification, webhook processing, dependency hygiene and account deletion. A literal line-by-line review of every file in the repository has not been completed.

## Changes applied on this branch

- Restrict HTTP CORS and WebSocket handshake origins to explicit configured origins plus localhost development origins. Remove broad `*.vercel.app` wildcard matching and disable credentialed CORS while the SPA continues using bearer Authorization headers.
- Add HSTS, frame denial, content-type protection and a strict referrer policy.
- Reject refresh-token JWTs on protected HTTP and STOMP connections. Reject access tokens for disabled or locked accounts.
- Add server-side STOMP authorization: private notification subscriptions must match the authenticated user's ID, admins are explicitly authorized, and client-to-broker `SEND` operations and unknown/private destinations are rejected. Public catalogue topics are explicitly allow-listed.
- Require provider-appropriate re-authentication for account deletion: current password for local accounts; a fresh verified Google ID token matching the stored Google subject and normalized email for Google-only accounts.
- Remove the hard-coded webhook signing-secret fallback. Webhook signature verification requires the dedicated webhook secret; simulated webhook signatures are restricted to explicit non-production profiles.
- Require live Razorpay credentials for production payment orders and refunds. Do not report synthetic orders/refunds as real provider successes. Development simulations use visibly marked test IDs and a non-production profile gate.
- Disable legacy direct order/verification endpoints that accepted caller-supplied amounts or marked signatures verified without booking ownership/reconciliation. Customer payment operations must use the authenticated booking-linked `/api/v1/payments/orders` and `/api/v1/payments/verify` APIs.
- Harden webhook reconciliation: use the raw signed request bytes, cap webhook payloads at 1 MB, accept Razorpay's `X-Razorpay-Event-Id` for event deduplication, reject reuse of an event ID with a different payload hash, parse payment details nested inside `order.paid`, reconcile final `refund.processed` events, reuse failed audit records on provider retries, reject unmatched/mismatched/unauthorized captures, and return a retryable 5xx when reconciliation fails.
- Handle the documented payment event order where a failed attempt can later be captured after a customer retries. Only the `FAILED → VERIFIED` recovery transition is permitted; a late payment on an expired/cancelled booking remains a manual-review conflict.
- Make Razorpay refunds idempotent using the persisted refund number as the `X-Refund-Idempotency` key. Only provider status `processed` marks a refund complete; `pending`/unknown outcomes remain `PROCESSING`, and the same key is reused for retries. Signed `refund.processed` webhooks apply final `processed`, `failed` or `reversed` status updates.
- Update frontend dependencies and lockfile. The lockfile remediation job reported zero npm vulnerabilities, and the frontend install, audit, type-check and production build passed on a prior branch snapshot. The frontend also stores the newest refresh token returned by the backend and reconnects STOMP using the current access token. Subsequent frontend changes still require the latest CI run to pass.
- Add Dependabot update configuration and CI jobs for Maven verification, npm audit/build, dependency review and CodeQL. CI uses the runner's Maven installation rather than the absent repository wrapper JAR. Workflow concurrency cancels obsolete runs on newer commits.

## High-priority remaining work

1. **Browser token storage:** the frontend still stores access and refresh JWTs in `localStorage`/`sessionStorage`. A successful XSS can read them. Move refresh tokens to Secure, HttpOnly, SameSite cookies with CSRF protection, keep access tokens short-lived, and coordinate HTTP/WebSocket authentication changes.
2. **Refresh-token lifecycle:** persist hashed refresh-token families, rotate on use, detect reuse, and revoke sessions on logout, password change, account suspension/deletion and credential reset. Current refresh JWTs are still stateless and cannot be revoked individually.
3. **Rate limiting:** add distributed throttling for login, registration, Google login, password reset, token refresh, payment order creation, webhook handling and public verification/AI endpoints. Use a shared store or edge WAF rather than relying only on in-memory counters.
4. **Upload hardening:** the review-media service checks declared content type, magic bytes and size/path constraints, but it still needs image decode/re-encoding, decoded-dimension/pixel limits and storage outside any executable/static web root.
6. **Secrets and history:** review Git history and deployment settings for credentials ever committed. Rotate any exposed JWT, MongoDB, Razorpay, Google, Gemini and VAPID credentials in their issuing dashboards. Removing a value from the current tree does not revoke it.
7. **Runtime configuration:** explicitly set `SPRING_PROFILES_ACTIVE=prod`, `CORS_ALLOWED_ORIGINS`, `JWT_SECRET`, MongoDB credentials, Razorpay API credentials and the dedicated `RAZORPAY_WEBHOOK_SECRET` in the production environment. Keep simulated payments disabled in production.
8. **Dependency/security alerts:** confirm the repository's Dependabot, secret-scanning and CodeQL alert pages in GitHub. The current connector could not retrieve the repository's existing alert lists, so alert counts and remediation of historical alerts are not independently verified.
9. **Full-source review:** complete a separate line-by-line review of all controllers, service methods, validation boundaries, database queries, serializers, scheduled jobs, external integrations and infrastructure configuration.

## GitHub and deployment settings still requiring owner-side verification

- Enable Dependabot alerts and security updates.
- Enable secret scanning and push protection.
- Configure branch protection/rulesets for `main`: require pull requests, successful required checks, no force pushes and no branch deletion.
- Confirm Render's `CORS_ALLOWED_ORIGINS` contains the exact production frontend origin(s), not wildcard origins.
- Verify Vercel/Render production deployment health after the merge and run a live payment/webhook test using Razorpay test credentials before enabling live mode.

## Verification discipline

A check only counts as passed when its result is visible for the exact commit being reviewed. Earlier green runs do not prove later commits are passing. The final merge should wait for the latest Maven tests, frontend audit/build, dependency review and CodeQL results. No secrets or provider credentials should be placed in this report.
