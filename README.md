# CertIssuer

Phase 1 provides the Maven WAR foundation, external configuration, MySQL nonce
schema, and LTI 1.3 login/launch validation. Phase 2 adds Keycloak-protected
admin course settings, student session dates, and an audit log. Phase 3 issues
immutable PDF certificates after server-side eligibility checks.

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
`src/main/resources/db/schema.sql`, `db/002_admin.sql`, and
`db/003_certificates.sql` using a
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
PDF and grading metadata. Revocation is permanent for the student, course,
and training cycle. Canvas remains read-only. Canvas course completion dates
are interpreted in the offset returned by Canvas; in-person courses use the
admin-entered session date. A course must have at least one Canvas completion
requirement, including for in-person training.

The MySQL integration tests run when `CERTISSUER_TEST_JDBC_URL`,
`CERTISSUER_TEST_DB_USER`, and `CERTISSUER_TEST_DB_PASSWORD` are set. Point them
at a dedicated test database with `db/002_admin.sql` and
`db/003_certificates.sql` already applied; the test account needs only the
runtime table privileges above. These tests insert data and do not clean it up.