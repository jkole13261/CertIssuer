# CertIssuer

Phase 1 provides the Maven WAR foundation, external configuration, MySQL nonce
schema, and LTI 1.3 login/launch validation. Phase 2 adds Keycloak-protected
admin course settings, student session dates, and an audit log. Phase 3 issues
immutable PDF certificate snapshots after server-side eligibility checks. Phase 4
adds public verification and admin monitoring.

## Build and configure

Use Java 17 and Maven to build the ROOT WAR:

```sh
mvn test
mvn package
```

Copy `config/certissuer.properties.example` to a protected file outside the
web application, fill in the deployment values, and set `CERTISSUER_CONFIG`
to its absolute path for Tomcat. Do not put live credentials in the repository.
The application requires HTTPS values for its public URLs and a MySQL JDBC URL.

Create the `certissuer` schema, then apply
`src/main/resources/db/schema.sql`, `db/002_admin.sql`,
`db/003_certificates.sql`, and `db/004_verification.sql` using a
schema-administration account. The runtime account cannot create or alter
tables. Grant it `INSERT` and `DELETE` on `certissuer.lti_used_nonces`, plus
`SELECT`, `INSERT`, and `UPDATE` on `admin_course_settings` and
`admin_session_dates`, `SELECT` and `INSERT` on `admin_audit_log`, and
`SELECT`, `INSERT`, and `UPDATE` on `certificate_branding` and
`issued_certificates`. The SQL scripts are also packaged in `WEB-INF/classes/db`
in the WAR; the runtime account never runs them.

Configure Keycloak's `keycloak.issuer`, `keycloak.client_id`, and
`keycloak.client_secret` for an OIDC client whose valid redirect URI includes
`https://certs.embertrack.com/admin/callback` and whose post-logout redirect
URI includes `https://certs.embertrack.com/admin`. The `cert-admin` client role
must be assigned on the Keycloak client named `certissuer`. Canvas API calls
from the admin area are GET-only; course settings and session dates are stored
in the local database.

Deploy `target/ROOT.war` to Tomcat 10.1. Tomcat's context configuration sets
session cookies to `Secure`, `HttpOnly`, and `SameSite=None`. Enable the launch
test page only in a controlled environment and disable it again after checking
the Canvas launch.

Admins must save certificate branding (department, logo, and signature) and
course settings before issuance. Uploaded images must be PNG or JPEG and no
larger than 2 MB. The admin preview is marked SAMPLE; issuance snapshots the
PDF and grading metadata. Revocation is permanent unless an administrator
explicitly reissues the revoked certificate. Reissue preserves the original
details and expiration, assigns a new number and verification code, and
records the link in the audit log. Canvas remains read-only. Canvas course completion dates
are interpreted in the offset returned by Canvas; in-person courses use the
admin-entered session date. A course must have at least one Canvas completion
requirement, including for in-person training.

Back up the database and stop the application before applying the Phase 4
migration; it backfills random verification codes and changes the certificate
uniqueness constraint. The migration requires MySQL's `RANDOM_BYTES` support.
New downloads add a verification URL and QR code to the stored PDF snapshot;
copies downloaded or printed before this upgrade cannot be modified remotely.

Verification is public and rate-limited to 60 requests per IP per minute per
application instance. Configure Tomcat's trusted-proxy settings to expose the
real client address when behind a reverse proxy; do not trust arbitrary
forwarded headers. For multiple instances, also enforce a shared per-IP limit
at the trusted proxy. Use matching server and MySQL time zones for date-based
status and monitoring.

The grade monitor checks active in-person certificates at most once per
database calendar day while the application is running. It logs Canvas
failures, preserves existing flags, and retries on the next day; it never
revokes automatically. New certificates snapshot the assignment and minimum
score. Older certificates use current course settings, with missing or
inapplicable settings flagged for review. Admin CSV exports filter by course
and inclusive completion-date range; for in-person certificates that date is
the session date. The expiring list includes today through 60 days from today.

The MySQL integration tests run when `CERTISSUER_TEST_JDBC_URL`,
`CERTISSUER_TEST_DB_USER`, and `CERTISSUER_TEST_DB_PASSWORD` are set. Point them
at a dedicated test database with `db/002_admin.sql`,
`db/003_certificates.sql` and `db/004_verification.sql` already applied; the test account needs only the
runtime table privileges above. These tests insert data and do not clean it up.