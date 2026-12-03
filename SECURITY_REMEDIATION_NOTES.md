# SmartTravel security remediation notes

## Scope and verification status

This branch contains initial security hardening based on a source inspection of the current `main` snapshot. It is not a certification that the application is vulnerability-free.

## Applied changes

- Restrict backend CORS patterns to localhost development origins plus explicit configured origins. Broad Vercel wildcard origin matching has been removed.
- Disable credentialed CORS because the current frontend sends bearer tokens in the Authorization header and does not require cross-origin cookies.
- Add HSTS with a one-year max-age and subdomains. Deploy only behind HTTPS; do not use HSTS on local HTTP development.
- Document the current browser token storage risk and the recommended coordinated migration to HttpOnly, Secure, SameSite refresh-token cookies.

## High-priority remaining work

1. **Token storage migration:** the frontend currently stores access and refresh JWTs in localStorage/sessionStorage. Any successful XSS can read them. Move refresh tokens to Secure, HttpOnly, SameSite cookies, keep access tokens short-lived, rotate refresh tokens, and revoke sessions server-side. This requires backend and frontend API contract changes and regression tests.
2. **JWT type enforcement:** validate access-token type on protected API requests, not only signature and expiry. Ensure refresh tokens cannot be accepted as access tokens.
3. **Refresh-token lifecycle:** persist a hashed refresh-token identifier or token-family record, rotate on use, detect reuse, and revoke on logout/password change/account suspension.
4. **Credential rotation:** review repository history and deployment environment variables for any credentials ever committed. Rotate any exposed keys (Razorpay, MongoDB, JWT, Google, Gemini, VAPID) in their issuing dashboards. Removing a value from the current tree does not revoke it.
5. **Dependency remediation:** run the committed npm lockfile through `npm audit` and Maven dependency scanning; update to supported patched dependency lines while validating compatibility. Do not blindly change framework major versions.
6. **Rate limiting:** enforce server-side throttling for login, registration, Google login, password reset, refresh, payment order creation and public verification endpoints.
7. **WebSocket authorization:** authorize the principal's user ID against notification destinations; do not trust client-supplied user IDs.
8. **Admin RBAC:** audit every admin controller/service for method-level authorization and ensure no alias route bypasses the same checks.
9. **Payments:** verify webhook signatures against raw request bytes, enforce idempotency, verify payment amount/currency/order ownership, and prevent replay.
10. **Uploads:** validate file type by content, size limits, image re-encoding, path normalization and storage access.
11. **Build verification:** CI runs Maven verify and npm audit + production build. Resolve all findings reported by these commands before merge.

## Operational settings to complete in GitHub

- Enable Dependabot alerts and security updates.
- Enable secret scanning and push protection.
- Configure branch protection/rulesets for `main`: require pull requests, required CI checks, no force pushes and no deletion.
- Require at least one review for future external contributions.
- Enable automatic security updates only after reviewing lockfile changes.

## Important

This report records source-level review and intended controls. It does not claim that tests, build, dependency audit, secret-history scans, live deployment verification, or GitHub Security alerts were executed by this connector.
