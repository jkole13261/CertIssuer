# CertIssuer

Phase 1 provides the Maven WAR foundation, external configuration, MySQL nonce
schema, and LTI 1.3 login/launch validation. Phase 2 adds Keycloak-protected
admin course settings, student session dates, and an audit log. Phase 3 issues
immutable PDF certificate snapshots after server-side eligibility checks. Phase 4
adds public verification and admin monitoring. Phase 5 adds class records and
optional email alerts.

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
`db/003_certificates.sql`, `db/004_verification.sql`, and
`db/005_records.sql` using a
schema-administration account. The runtime account cannot create or alter
tables. Grant it `INSERT` and `DELETE` on `certissuer.lti_used_nonces`, plus
`SELECT`, `INSERT`, and `UPDATE` on `admin_course_settings` and
`admin_session_dates`, `SELECT` and `INSERT` on `admin_audit_log`, and
`SELECT`, `INSERT`, and `UPDATE` on `certificate_branding` and
`issued_certificates`; `SELECT`, `INSERT`, and `UPDATE` on `class_sessions`,
`class_attendees`, `attendee_job_titles`, and `canvas_monitor_status`; and
`SELECT` and `INSERT` on `alert_daily`. The SQL scripts are also packaged in `WEB-INF/classes/db`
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

Admins can open an issued certificate's PDF from the Certificates page and
print it using the browser's PDF viewer. Revoked certificates cannot be opened
for printing; reissue one first when appropriate.
If an issued certificate has the wrong course title, use **Correct course
title** on the Certificates page. Confirm the corrected title and reason: the
original is revoked and an audited replacement with a new number and
verification link is created. The remaining certificate details and artwork
are preserved. Editing course settings alone does not change existing
certificates.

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

Anyone with a verification link can download the corresponding valid
certificate PDF, including its details and artwork. Treat the link as a
bearer credential when sharing it. Revoked or expired certificates remain
verifiable but cannot be downloaded through this page.

The grade monitor checks active in-person certificates at most once per
database calendar day while the application is running. It logs Canvas
failures, preserves existing flags, and retries on the next day; it never
revokes automatically. New certificates snapshot the assignment and minimum
score. Older certificates use current course settings, with missing or
inapplicable settings flagged for review. Admin CSV exports filter by course
and inclusive completion-date range; for in-person certificates that date is
the session date. The expiring list includes today through 60 days from today.

The Phase 5 migration backfills records for the session dates still present in
Phase 4. Earlier overwritten dates cannot be recovered. Backfilled course
names and hours use the settings available at migration time; content, trainer,
qualifications, job titles, and results were not previously stored. Where no
matching certificate supplies a name, the record identifies the attendee by
Canvas student ID. New records snapshot course details when the first attendee
is assigned to a course and date. The result is the Canvas grade recorded when
the admin applies the session date; reapplying the date refreshes that
attendee's recorded result and job title. The certificate number is looked up
when the PDF is downloaded, including certificates issued later. Records are
not automatically deleted. Each download is recorded in the audit log. If
course settings or Canvas record details are unavailable when the date is
applied, the admin is warned: the session snapshot uses zero hours and blank
settings when settings are missing, or a course ID when the Canvas course name
is unavailable. Course snapshots are not replaced by later settings.

Email is disabled if any SMTP setting is blank. Set `smtp.host`, `smtp.port`,
`smtp.username`, `smtp.password`, `smtp.from`, and `smtp.admin_to` in the
external config file to enable authenticated SMTP with required STARTTLS and
server identity verification. The admin home page includes a test button and
the last successful daily Canvas check (in the database time zone). Alerts
contain no grades. Alert delivery is attempted at most once per problem per
database calendar day, including when SMTP is unavailable; failures are logged
and do not prevent normal application operation. A failed delivery is not
retried that day.

The MySQL integration tests run when `CERTISSUER_TEST_JDBC_URL`,
`CERTISSUER_TEST_DB_USER`, and `CERTISSUER_TEST_DB_PASSWORD` are set. Point them
at a dedicated test database with `db/002_admin.sql`,
`db/003_certificates.sql`, `db/004_verification.sql`, and `db/005_records.sql`
already applied; the test account needs only the
runtime table privileges above. These tests insert data and do not clean it up.