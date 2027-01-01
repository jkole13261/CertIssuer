# CertIssuer

Phase 1 provides the Maven WAR foundation, external configuration, MySQL nonce
schema, and LTI 1.3 login/launch validation. The `/lti/test` page displays only
validated launch data and is disabled unless `lti.test_page_enabled=true`.
Canvas eligibility checks and certificate issuing are intentionally not part
of this phase.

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
`src/main/resources/db/schema.sql` using a schema-administration account. The
runtime account needs only `INSERT` and `DELETE` on
`certissuer.lti_used_nonces`; it does not need schema-creation privileges.

Deploy `target/ROOT.war` to Tomcat 10.1. Tomcat's context configuration sets
session cookies to `Secure`, `HttpOnly`, and `SameSite=None`. Enable the launch
test page only in a controlled environment and disable it again after checking
the Canvas launch.