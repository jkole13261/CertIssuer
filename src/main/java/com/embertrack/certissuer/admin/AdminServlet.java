package com.embertrack.certissuer.admin;

import com.embertrack.certissuer.config.DriverManagerDataSource;
import com.embertrack.certissuer.certificate.CertificatePdf;
import com.embertrack.certissuer.certificate.CertificateRepository;
import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.MultipartConfig;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.Part;
import org.owasp.encoder.Encode;

import java.io.IOException;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

@WebServlet(urlPatterns = {"/admin", "/admin/*"})
@MultipartConfig(maxFileSize = 2097152, maxRequestSize = 4300000)
public final class AdminServlet extends HttpServlet {
    private static final int PAGE_SIZE = 25;

    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {
        String path = request.getPathInfo();
        if ("/login".equals(path)) {
            try {
                response.sendRedirect(service(request, KeycloakClient.class)
                        .authorizationUrl(service(request, AdminSessionStore.class), response));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ServletException("Keycloak sign-in was interrupted", e);
            }
            return;
        }
        AdminSessionStore sessions = service(request, AdminSessionStore.class);
        AdminSessionStore.AdminSession session = sessions.get(request, response);
        if (session == null) {
            response.sendRedirect(request.getContextPath() + "/admin/login");
            return;
        }
        try {
            if ("/course".equals(path)) {
                showCourse(request, response, session);
            } else if ("/sessions".equals(path)) {
                showSessions(request, response, session);
            } else if ("/audit".equals(path)) {
                showAudit(request, response, session);
            } else if ("/branding".equals(path)) {
                showBranding(request, response, session);
            } else if ("/preview".equals(path)) {
                preview(request, response);
            } else if ("/certificates".equals(path)) {
                showCertificates(request, response, session);
            } else if ("/certificate-print".equals(path)) {
                printCertificate(request, response);
            } else if ("/export".equals(path)) {
                exportCertificates(request, response);
            } else if ("/class-record".equals(path)) {
                downloadClassRecord(request, response, session);
            } else {
                showCourses(request, response, session);
            }
        } catch (SQLException e) {
            throw new ServletException("Admin data could not be loaded", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ServletException("Canvas request was interrupted", e);
        } catch (IllegalArgumentException e) {
            page(response, HttpServletResponse.SC_BAD_REQUEST, "Invalid request",
                    "A valid course or page value is required.", request.getContextPath() + "/admin");
        }
    }

    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {
        request.setCharacterEncoding("UTF-8");
        AdminSessionStore sessions = service(request, AdminSessionStore.class);
        AdminSessionStore.AdminSession session = sessions.get(request, response);
        if (session == null) {
            response.sendRedirect(request.getContextPath() + "/admin/login");
            return;
        }
        String csrf;
        try {
            csrf = request.getParameter("csrf");
        } catch (IllegalStateException e) {
            page(response, 413, "Upload too large", "Each image must be at most 2 MB.", "/admin/branding");
            return;
        }
        if (!AdminSessionStore.validCsrf(session, csrf)) {
            page(response, HttpServletResponse.SC_FORBIDDEN, "Request rejected",
                    "The security token was missing or invalid. Reload the page and try again.", "/admin");
            return;
        }
        String path = request.getPathInfo();
        if ("/logout".equals(path)) {
            sessions.invalidate(request, response);
            try {
                response.sendRedirect(service(request, KeycloakClient.class).logoutUrl(session.idToken()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ServletException("Keycloak logout was interrupted", e);
            }
            return;
        }
        try {
            if ("/course".equals(path)) {
                saveCourse(request, response, session);
            } else if ("/sessions".equals(path)) {
                saveSessions(request, response, session);
            } else if ("/branding".equals(path)) {
                saveBranding(request, response, session);
            } else if ("/revoke".equals(path)) {
                revoke(request, response, session);
            } else if ("/reissue".equals(path)) {
                reissue(request, response, session);
            } else if ("/correct-title".equals(path)) {
                correctTitle(request, response, session);
            } else if ("/test-email".equals(path)) {
                testEmail(request, response, session);
            } else {
                response.sendError(HttpServletResponse.SC_NOT_FOUND);
            }
        } catch (SQLException e) {
            throw new ServletException("Admin data could not be saved", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ServletException("Canvas request was interrupted", e);
        }
    }

    private void showCourses(HttpServletRequest request, HttpServletResponse response,
                             AdminSessionStore.AdminSession session)
            throws SQLException, IOException, InterruptedException {
        AdminRepository repository = repository(request);
        int page = parsePage(request.getParameter("page"));
        StringBuilder body = new StringBuilder("<h1>Courses</h1><p>Choose a course to configure certificates.</p>");
        try {
            String success = repository.lastCanvasSuccess();
            body.append("<p>Last successful Canvas check: ")
                    .append(success == null ? "Never" : h(success)).append("</p>");
        } catch (SQLException e) {
            java.util.logging.Logger.getLogger(AdminServlet.class.getName())
                    .log(java.util.logging.Level.WARNING, "Could not load Canvas monitor status", e);
            body.append("<p class=\"notice\">Canvas check status is unavailable.</p>");
        }
        body.append("<form method=\"post\" action=\"").append(h(request.getContextPath()))
                .append("/admin/test-email\"><input type=\"hidden\" name=\"csrf\" value=\"")
                .append(h(session.csrfToken())).append("\"><button type=\"submit\">Send test email</button></form>");
        body.append("<h2>Class record PDF</h2><form method=\"get\" action=\"")
                .append(h(request.getContextPath())).append("/admin/class-record\">")
                .append("<label for=\"record_course\">Canvas course ID</label>")
                .append("<input required type=\"number\" min=\"1\" id=\"record_course\" name=\"course_id\">")
                .append("<label for=\"home_record_date\">Session date</label>")
                .append("<input required type=\"date\" id=\"home_record_date\" name=\"date\">")
                .append("<button type=\"submit\">Download class record</button></form>");
        try {
            List<Map<String, Object>> courses = service(request, CanvasClient.class).courses();
            int pages = Math.max(1, (courses.size() + PAGE_SIZE - 1) / PAGE_SIZE);
            page = Math.min(page, pages);
            body.append("<table><thead><tr><th>Course</th><th>Status</th><th></th></tr></thead><tbody>");
            for (Map<String, Object> course : courses.subList((page - 1) * PAGE_SIZE,
                    Math.min(page * PAGE_SIZE, courses.size()))) {
                long id = numericId(course.get("id"));
                boolean configured = repository.getSettings(id) != null;
                body.append("<tr><td>").append(h(text(course.get("name"), "Untitled course")))
                        .append(" <small>").append(h(text(course.get("course_code"), ""))).append("</small></td>")
                        .append("<td>").append(configured ? "Set up" : "Not set up").append("</td><td><a href=\"")
                        .append(request.getContextPath()).append("/admin/course?id=").append(id)
                        .append("\">Open</a></td></tr>");
            }
            body.append("</tbody></table><nav>");
            if (page > 1) body.append("<a href=\"?page=").append(page - 1).append("\">Previous</a> ");
            body.append("Page ").append(page).append(" of ").append(pages);
            if (page < pages) body.append(" <a href=\"?page=").append(page + 1).append("\">Next</a>");
            body.append("</nav>");
        } catch (IOException e) {
            body.append("<p class=\"notice\">Canvas is currently unavailable. Course data could not be loaded; ")
                    .append("please try again later.</p>");
        }
        render(request, response, session, body.toString());
    }

    private void testEmail(HttpServletRequest request, HttpServletResponse response,
                           AdminSessionStore.AdminSession session) throws IOException {
        AlertService alerts = service(request, AlertService.class);
        if (!alerts.enabled()) {
            render(request, response, session, "<h1>Test email</h1><p>Email is disabled in the external configuration.</p>");
            return;
        }
        try {
            alerts.sendTest();
            render(request, response, session, "<h1>Test email</h1><p>Test email sent.</p>");
        } catch (jakarta.mail.MessagingException | IllegalArgumentException e) {
            java.util.logging.Logger.getLogger(AdminServlet.class.getName())
                    .log(java.util.logging.Level.WARNING, "Test email failed", e);
            response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
            render(request, response, session, "<h1>Test email</h1><p class=\"notice\">"
                    + "Test email could not be sent. Check the SMTP configuration and application logs.</p>");
        }
    }

    private void showCourse(HttpServletRequest request, HttpServletResponse response,
                            AdminSessionStore.AdminSession session)
            throws SQLException, IOException, InterruptedException {
        long courseId = courseId(request);
        AdminRepository.CourseSettings settings = repository(request).getSettings(courseId);
        List<Map<String, Object>> assignments;
        String notice = "";
        boolean available = true;
        try {
            assignments = service(request, CanvasClient.class).assignments(courseId);
        } catch (IOException e) {
            assignments = List.of();
            notice = "<p class=\"notice\">Canvas is currently unavailable. Assignment options could not be loaded.</p>";
            available = false;
        }
        StringBuilder body = new StringBuilder("<h1>Course settings</h1><p><a href=\"")
                .append(request.getContextPath()).append("/admin\">Courses</a></p>").append(notice);
        if (available) {
            body.append("<form method=\"post\" action=\"").append(request.getContextPath())
                    .append("/admin/course\"><input type=\"hidden\" name=\"csrf\" value=\"")
                    .append(h(session.csrfToken())).append("\"><input type=\"hidden\" name=\"course_id\" value=\"")
                    .append(courseId).append("\">");
            input(body, "certificate_title", "Certificate title", setting(settings, "title", ""));
            input(body, "hours", "Hours", setting(settings, "hours", ""));
            input(body, "instructor", "Instructor name", setting(settings, "instructor", ""));
            body.append("<label for=\"trainer_name\">Trainer name</label><input id=\"trainer_name\" "
                    + "name=\"trainer_name\" maxlength=\"200\" value=\"")
                    .append(h(setting(settings, "trainerName", ""))).append("\">");
            body.append("<label for=\"content_summary\">Content summary</label><textarea id=\"content_summary\" "
                    + "name=\"content_summary\" maxlength=\"10000\">")
                    .append(h(setting(settings, "contentSummary", ""))).append("</textarea>");
            body.append("<label for=\"trainer_qualifications\">Trainer qualifications</label>"
                    + "<textarea id=\"trainer_qualifications\" name=\"trainer_qualifications\" maxlength=\"10000\">")
                    .append(h(setting(settings, "trainerQualifications", ""))).append("</textarea>");
            input(body, "cycle", "Training cycle", setting(settings, "cycle", ""));
            input(body, "expiration_months", "Expiration in months", setting(settings, "expirationMonths", "12"));
            input(body, "minimum_score", "Minimum score", setting(settings, "minimumScore", "0"));
            body.append("<label><input type=\"checkbox\" name=\"online_only\" value=\"true\"")
                    .append(settings != null && settings.onlineOnly() ? " checked" : "")
                    .append("> Online only</label><label for=\"assignment_id\">In-person assignment</label>")
                    .append("<select id=\"assignment_id\" name=\"assignment_id\"><option value=\"\">None</option>");
            for (Map<String, Object> assignment : assignments) {
                long id = numericId(assignment.get("id"));
                body.append("<option value=\"").append(id).append("\"");
                if (settings != null && settings.inPersonAssignmentId() != null
                        && settings.inPersonAssignmentId() == id) body.append(" selected");
                body.append(">").append(h(text(assignment.get("name"), "Assignment " + id))).append("</option>");
            }
            body.append("</select><button type=\"submit\">Save settings</button></form>");
        }
        body.append("<p><a href=\"")
                .append(request.getContextPath()).append("/admin/sessions?course_id=").append(courseId)
                .append("\">Manage session dates</a></p>");
        render(request, response, session, body.toString());
    }

    private void saveCourse(HttpServletRequest request, HttpServletResponse response,
                            AdminSessionStore.AdminSession session)
            throws SQLException, IOException, InterruptedException {
        try {
            long courseId = longParameter(request, "course_id");
            String title = required(request, "certificate_title", 200);
            String instructor = required(request, "instructor", 200);
            String trainerName = optional(request, "trainer_name", 200);
            String summary = optional(request, "content_summary", 10000);
            String qualifications = optional(request, "trainer_qualifications", 10000);
            String cycle = required(request, "cycle", 40);
            BigDecimal hours = decimal(request, "hours", true);
            BigDecimal score = decimal(request, "minimum_score", false);
            int expiration = Integer.parseInt(request.getParameter("expiration_months"));
            if (expiration < 1 || score.compareTo(BigDecimal.ZERO) < 0) {
                throw new IllegalArgumentException("Expiration must be positive and minimum score cannot be negative.");
            }
            boolean online = "true".equals(request.getParameter("online_only"));
            String assignmentValue = request.getParameter("assignment_id");
            Long assignmentId = assignmentValue == null || assignmentValue.isBlank()
                    ? null : Long.parseLong(assignmentValue);
            if (assignmentId != null) {
                boolean exists = service(request, CanvasClient.class).assignments(courseId).stream()
                        .anyMatch(a -> String.valueOf(a.get("id")).equals(String.valueOf(assignmentId)));
                if (!exists) throw new IllegalArgumentException("Choose an assignment from this course.");
            }
            repository(request).saveSettings(new AdminRepository.CourseSettings(courseId, title, hours, instructor,
                    cycle, expiration, online, assignmentId, score, summary, trainerName, qualifications),
                    session.displayName());
            response.sendRedirect(request.getContextPath() + "/admin/course?id=" + courseId);
        } catch (IOException e) {
            page(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "Canvas unavailable",
                    "Canvas is currently unavailable. Assignment settings were not saved; please try again.",
                    request.getContextPath() + "/admin/course?id=" + request.getParameter("course_id"));
        } catch (IllegalArgumentException e) {
            page(response, HttpServletResponse.SC_BAD_REQUEST, "Invalid course settings",
                    e.getMessage(), "/admin");
        }
    }

    private void showSessions(HttpServletRequest request, HttpServletResponse response,
                              AdminSessionStore.AdminSession session)
            throws SQLException, IOException, InterruptedException {
        long courseId = courseId(request);
        List<Map<String, Object>> roster;
        try {
            roster = service(request, CanvasClient.class).students(courseId);
        } catch (IOException e) {
            render(request, response, session, "<h1>Session dates</h1><p class=\"notice\">Canvas is currently unavailable. "
                    + "The student roster could not be loaded; please try again later.</p>");
            return;
        }
        AdminRepository repository = repository(request);
        Map<Long, AdminRepository.SessionDate> dates = new HashMap<>();
        for (AdminRepository.SessionDate date : repository.sessionDates(courseId)) dates.put(date.studentId(), date);
        Map<Long, String> jobTitles = repository.jobTitles();
        AdminRepository.CourseSettings settings = repository.getSettings(courseId);
        Map<Long, String> grades = new HashMap<>();
        if (settings != null && settings.inPersonAssignmentId() != null) {
            try {
                for (Map<String, Object> submission :
                        service(request, CanvasClient.class).submissions(courseId, settings.inPersonAssignmentId())) {
                    if (submission.get("user_id") != null) {
                        grades.put(Long.parseLong(String.valueOf(submission.get("user_id"))),
                                text(submission.get("grade"), "—"));
                    }
                }
            } catch (IOException e) {
                render(request, response, session, "<h1>Session dates</h1><p class=\"notice\">Canvas is currently "
                        + "unavailable. The in-person assignment grades could not be loaded.</p>");
                return;
            }
        }
        StringBuilder body = new StringBuilder("<h1>Session dates</h1><p><a href=\"")
                .append(request.getContextPath()).append("/admin/course?id=").append(courseId)
                .append("\">Course settings</a></p><form method=\"post\" action=\"")
                .append(request.getContextPath()).append("/admin/sessions\"><input type=\"hidden\" name=\"csrf\" value=\"")
                .append(h(session.csrfToken())).append("\"><input type=\"hidden\" name=\"course_id\" value=\"")
                .append(courseId).append("\"><label for=\"session_date\">Session date</label>")
                .append("<input required type=\"date\" id=\"session_date\" name=\"session_date\" max=\"")
                .append(LocalDate.now()).append("\"><table><thead><tr><th>Select</th><th>Student</th>")
                .append("<th>Job title</th><th>Module progress</th><th>In-person grade</th><th>Session date</th>")
                .append("</tr></thead><tbody>");
        try {
            for (Map<String, Object> student : roster) {
                long studentId = numericId(student.get("id"));
                String name = text(student.get("name"), "Student " + studentId);
                List<Map<String, Object>> modules = service(request, CanvasClient.class)
                        .moduleProgress(courseId, studentId);
                body.append("<tr><td><input type=\"checkbox\" name=\"student_id\" value=\"")
                        .append(studentId).append("\"></td><td>").append(h(name))
                        .append("</td><td><input aria-label=\"Job title for ").append(h(name))
                        .append("\" name=\"job_title_").append(studentId).append("\" maxlength=\"200\" value=\"")
                        .append(h(jobTitles.getOrDefault(studentId, ""))).append("\"></td><td>");
                if (modules.isEmpty()) body.append("No modules");
                else {
                    List<String> progress = new ArrayList<>();
                    for (Map<String, Object> module : modules) {
                        progress.add(text(module.get("name"), "Module") + ": "
                                + text(module.get("state"), "unknown"));
                    }
                    body.append(h(String.join("; ", progress)));
                }
                body.append("</td><td>").append(h(grades.getOrDefault(studentId, "—"))).append("</td><td>");
                AdminRepository.SessionDate date = dates.get(studentId);
                if (date != null) {
                    body.append(h(date.date().toString())).append("<br><small>Entered by ")
                            .append(h(date.enteredBy())).append(" on ").append(h(date.enteredAt().toString()))
                            .append("</small>");
                } else body.append("—");
                body.append("</td></tr>");
            }
        } catch (IOException e) {
            render(request, response, session, "<h1>Session dates</h1><p class=\"notice\">Canvas is currently unavailable. "
                    + "Module progress could not be loaded; please try again later.</p>");
            return;
        }
        body.append("</tbody></table><button type=\"submit\">Apply date to selected students</button></form>")
                .append("<h2>Class record PDF</h2><form method=\"get\" action=\"")
                .append(h(request.getContextPath())).append("/admin/class-record\">")
                .append("<input type=\"hidden\" name=\"course_id\" value=\"").append(courseId).append("\">")
                .append("<label for=\"record_date\">Session date</label>")
                .append("<input required type=\"date\" id=\"record_date\" name=\"date\">")
                .append("<button type=\"submit\">Download class record</button></form>");
        render(request, response, session, body.toString());
    }

    private void downloadClassRecord(HttpServletRequest request, HttpServletResponse response,
                                     AdminSessionStore.AdminSession session) throws SQLException, IOException {
        long course = courseId(request);
        String dateValue = request.getParameter("date");
        if (dateValue == null) throw new IllegalArgumentException("Session date is required.");
        LocalDate date;
        try {
            date = LocalDate.parse(dateValue);
        } catch (java.time.format.DateTimeParseException e) {
            throw new IllegalArgumentException("Invalid session date.", e);
        }
        ClassRecords records = new ClassRecords(service(request, DriverManagerDataSource.class));
        ClassRecords.Record record = records.find(course, date);
        if (record == null) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        byte[] pdf = ClassRecordPdf.render(record);
        records.logDownload(course, date, session.displayName());
        response.setContentType("application/pdf");
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Content-Disposition", "attachment; filename=\"class-record-" + course + "-" + date + ".pdf\"");
        response.setContentLength(pdf.length);
        response.getOutputStream().write(pdf);
    }

    private void saveSessions(HttpServletRequest request, HttpServletResponse response,
                              AdminSessionStore.AdminSession session)
            throws SQLException, IOException, InterruptedException {
        try {
            long courseId = longParameter(request, "course_id");
            LocalDate date = LocalDate.parse(request.getParameter("session_date"));
            if (date.isAfter(LocalDate.now())) throw new IllegalArgumentException("Session date cannot be in the future.");
            String[] selected = request.getParameterValues("student_id");
            if (selected == null || selected.length == 0 || selected.length > 500) {
                throw new IllegalArgumentException("Select between 1 and 500 students.");
            }
            List<Long> ids = new ArrayList<>();
            for (String value : selected) ids.add(Long.parseLong(value));
            List<Map<String, Object>> roster;
            try {
                roster = service(request, CanvasClient.class).students(courseId);
            } catch (IOException e) {
                page(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "Canvas unavailable",
                        "Canvas is currently unavailable. Session dates were not saved; please try again.",
                        request.getContextPath() + "/admin/sessions?course_id=" + courseId);
                return;
            }
            Map<Long, String> names = new HashMap<>();
            for (Map<String, Object> student : roster) {
                long id = numericId(student.get("id"));
                names.put(id, text(student.get("name"), "Student " + id));
            }
            if (!names.keySet().containsAll(ids)) throw new IllegalArgumentException("One or more selected students are not in this course.");
            CanvasClient canvas = service(request, CanvasClient.class);
            String courseName = "Course " + courseId;
            boolean recordIncomplete = false;
            Map<Long, String> grades = new HashMap<>();
            try {
                Object canvasName = canvas.course(courseId).get("name");
                if (canvasName == null || canvasName.toString().isBlank()) recordIncomplete = true;
                else courseName = canvasName.toString();
                AdminRepository.CourseSettings settings = repository(request).getSettings(courseId);
                if (settings == null) recordIncomplete = true;
                if (settings != null && settings.inPersonAssignmentId() != null) {
                    for (Map<String, Object> submission : canvas.submissions(courseId, settings.inPersonAssignmentId())) {
                        if (submission.get("user_id") != null) {
                            try {
                                grades.put(numericId(submission.get("user_id")), text(submission.get("grade"), ""));
                            } catch (IllegalArgumentException e) {
                                recordIncomplete = true;
                            }
                        }
                    }
                }
            } catch (IOException e) {
                java.util.logging.Logger.getLogger(AdminServlet.class.getName())
                        .log(java.util.logging.Level.WARNING, "Could not load class record details", e);
                recordIncomplete = true;
            }
            if (courseName.length() > 200) {
                courseName = "Course " + courseId;
                recordIncomplete = true;
            }
            List<AdminRepository.Attendee> attendees = new ArrayList<>();
            for (long id : ids) {
                String name = names.get(id);
                if (name.length() > 255) {
                    name = "Student " + id;
                    recordIncomplete = true;
                }
                String result = grades.getOrDefault(id, recordIncomplete ? "Unavailable" : "");
                if (result.length() > 255) {
                    result = "Unavailable";
                    recordIncomplete = true;
                }
                attendees.add(new AdminRepository.Attendee(id, name, optional(request, "job_title_" + id, 200), result));
            }
            repository(request).applySessionDate(courseId, ids, date, session.displayName(), courseName, attendees);
            if (recordIncomplete) {
                page(response, HttpServletResponse.SC_OK, "Session dates saved",
                        "Some class record details were unavailable from Canvas. Review the record and reapply the date to refresh attendee results.",
                        request.getContextPath() + "/admin/sessions?course_id=" + courseId);
            } else {
                response.sendRedirect(request.getContextPath() + "/admin/sessions?course_id=" + courseId);
            }
        } catch (IllegalArgumentException e) {
            page(response, HttpServletResponse.SC_BAD_REQUEST, "Invalid session date",
                    e.getMessage(), "/admin");
        }
    }

    private void showAudit(HttpServletRequest request, HttpServletResponse response,
                           AdminSessionStore.AdminSession session) throws SQLException, IOException {
        StringBuilder body = new StringBuilder("<h1>Audit log</h1><table><thead><tr><th>When</th><th>Who</th>")
                .append("<th>Action</th><th>Course</th><th>Details</th></tr></thead><tbody>");
        for (AdminRepository.AuditEntry entry : repository(request).auditLog()) {
            body.append("<tr><td>").append(h(entry.changedAt().toString())).append("</td><td>")
                    .append(h(entry.changedBy())).append("</td><td>").append(h(entry.action())).append("</td><td>")
                    .append(entry.courseId() == null ? "—" : entry.courseId()).append("</td><td>")
                    .append(h(entry.details())).append("</td></tr>");
        }
        body.append("</tbody></table>");
        render(request, response, session, body.toString());
    }

    private void showBranding(HttpServletRequest request, HttpServletResponse response,
                              AdminSessionStore.AdminSession session) throws SQLException, IOException {
        CertificateRepository.Branding branding = certificates(request).branding();
        StringBuilder body = new StringBuilder("<h1>Certificate branding</h1><form method=\"post\" "
                + "enctype=\"multipart/form-data\" action=\"").append(h(request.getContextPath()))
                .append("/admin/branding\"><input type=\"hidden\" name=\"csrf\" value=\"")
                .append(h(session.csrfToken())).append("\">");
        input(body, "department", "Department name", branding == null ? "" : branding.department());
        body.append("<label>Logo (PNG or JPG, maximum 2 MB)</label><input type=\"file\" name=\"logo\" "
                + "accept=\"image/png,image/jpeg\"").append(branding == null ? " required" : "").append(">")
                .append("<label>Instructor signature (PNG or JPG, maximum 2 MB)</label>"
                + "<input type=\"file\" name=\"signature\" accept=\"image/png,image/jpeg\"")
                .append(branding == null ? " required" : "").append("><p>Leave images empty to keep existing files.</p>"
                + "<button type=\"submit\">Save branding</button></form>");
        if (branding != null) body.append("<p><a href=\"").append(h(request.getContextPath()))
                .append("/admin/preview\">Download SAMPLE preview</a></p>");
        render(request, response, session, body.toString());
    }

    private void saveBranding(HttpServletRequest request, HttpServletResponse response,
                              AdminSessionStore.AdminSession session) throws SQLException, IOException, ServletException {
        try {
            String department = required(request, "department", 200);
            CertificateRepository repository = certificates(request);
            CertificateRepository.Branding previous = repository.branding();
            byte[] logo = image(request.getPart("logo"), previous == null ? null : previous.logo());
            byte[] signature = image(request.getPart("signature"), previous == null ? null : previous.signature());
            repository.saveBranding(new CertificateRepository.Branding(department, logo, signature), session.subject());
            response.sendRedirect(request.getContextPath() + "/admin/branding");
        } catch (IllegalArgumentException e) {
            page(response, HttpServletResponse.SC_BAD_REQUEST, "Invalid branding", e.getMessage(),
                    request.getContextPath() + "/admin/branding");
        } catch (IllegalStateException e) {
            page(response, 413, "Upload too large", "Each image must be at most 2 MB.",
                    request.getContextPath() + "/admin/branding");
        }
    }

    static byte[] image(Part part, byte[] previous) throws IOException {
        if (part == null || part.getSize() == 0) {
            if (previous == null) throw new IllegalArgumentException("Both a logo and a signature are required.");
            return previous;
        }
        if (part.getSize() > 2_097_152) throw new IllegalArgumentException("Each image must be at most 2 MB.");
        byte[] bytes;
        try (var in = part.getInputStream()) { bytes = in.readNBytes(2_097_153); }
        if (bytes.length > 2_097_152) throw new IllegalArgumentException("Each image must be at most 2 MB.");
        try (ImageInputStream stream = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) throw new IllegalArgumentException("Images must be valid PNG or JPG files.");
            ImageReader reader = readers.next();
            try {
                String format = reader.getFormatName();
                if (!"PNG".equalsIgnoreCase(format) && !"JPEG".equalsIgnoreCase(format))
                    throw new IllegalArgumentException("Images must be valid PNG or JPG files.");
                reader.setInput(stream);
                int width = reader.getWidth(0), height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || (long) width * height > 16_000_000)
                    throw new IllegalArgumentException("Image dimensions are too large.");
                if (reader.read(0) == null) throw new IllegalArgumentException("Image could not be decoded.");
            } finally {
                reader.dispose();
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("Images must be valid PNG or JPG files.", e);
        }
        return bytes;
    }

    private void preview(HttpServletRequest request, HttpServletResponse response) throws SQLException, IOException {
        CertificateRepository.Branding branding = certificates(request).branding();
        if (branding == null) {
            page(response, HttpServletResponse.SC_BAD_REQUEST, "Branding required",
                    "Save a department, logo and signature before previewing.", request.getContextPath() + "/admin/branding");
            return;
        }
        LocalDate today = LocalDate.now();
        CertificateRepository.Certificate sample = new CertificateRepository.Certificate("SAMPLE", 0, 0, "SAMPLE",
                "Sample Student", "Sample Course", new BigDecimal("8"), "Sample Instructor", branding.department(),
                today, today.plusYears(1), null, null, null, false, null);
        response.setContentType("application/pdf");
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Content-Disposition", "inline; filename=\"sample.pdf\"");
        response.getOutputStream().write(CertificatePdf.render(sample, branding, true));
    }

    private void showCertificates(HttpServletRequest request, HttpServletResponse response,
                                  AdminSessionStore.AdminSession session) throws SQLException, IOException {
        String query = request.getParameter("q");
        if (query == null) query = "";
        if (query.length() > 200) throw new IllegalArgumentException("Search is too long");
        int page = parsePage(request.getParameter("page"));
        List<CertificateRepository.Certificate> results = certificates(request).search(query, page);
        StringBuilder body = new StringBuilder("<h1>Issued certificates</h1><form method=\"get\"><label>Search "
                + "<input name=\"q\" value=\"").append(h(query)).append("\"></label><button>Search</button></form>")
                .append("<table><tr><th>Number</th><th>Student</th>"
                        + "<th>Course</th><th>Cycle</th><th>Status</th><th>Action</th></tr>");
        for (CertificateRepository.Certificate c : results.subList(0, Math.min(200, results.size()))) {
            body.append("<tr><td>").append(h(c.number())).append("</td><td>").append(h(c.studentName()))
                    .append(" (").append(c.studentId()).append(")</td><td>").append(h(c.title()))
                    .append(" (").append(c.courseId()).append(")</td><td>").append(h(c.cycle()))
                    .append("</td><td>").append(c.revoked() ? "Revoked: " + h(c.revocationReason()) : "Issued")
                    .append("</td><td>");
            if (!c.revoked()) body.append("<a href=\"").append(h(request.getContextPath()))
                    .append("/admin/certificate-print?number=").append(Encode.forUriComponent(c.number()))
                    .append("\">Open PDF to print</a><form method=\"post\" action=\"").append(h(request.getContextPath()))
                    .append("/admin/revoke\"><input type=\"hidden\" name=\"csrf\" value=\"").append(h(session.csrfToken()))
                    .append("\"><input type=\"hidden\" name=\"number\" value=\"").append(h(c.number()))
                    .append("\"><label>Reason <input required maxlength=\"850\" name=\"reason\"></label>"
                            + "<button type=\"submit\">Revoke</button></form>")
                    .append("<details><summary>Correct course title</summary><p>This revokes the existing certificate "
                            + "and creates a replacement with a new number and verification link.</p>")
                    .append("<form method=\"post\" action=\"").append(h(request.getContextPath()))
                    .append("/admin/correct-title\"><input type=\"hidden\" name=\"csrf\" value=\"")
                    .append(h(session.csrfToken())).append("\"><input type=\"hidden\" name=\"number\" value=\"")
                    .append(h(c.number())).append("\"><label>Correct course title "
                            + "<input required maxlength=\"200\" name=\"title\" value=\"").append(h(c.title()))
                    .append("\"></label><label>Reason <input required maxlength=\"500\" name=\"reason\"></label>")
                    .append("<label><input required type=\"checkbox\" name=\"confirm\" value=\"yes\"> "
                            + "Revoke this certificate and issue its replacement</label>")
                    .append("<button type=\"submit\">Correct and reissue</button></form></details>");
            else body.append("<form method=\"post\" action=\"").append(h(request.getContextPath()))
                    .append("/admin/reissue\"><input type=\"hidden\" name=\"csrf\" value=\"").append(h(session.csrfToken()))
                    .append("\"><input type=\"hidden\" name=\"number\" value=\"").append(h(c.number()))
                    .append("\"><button type=\"submit\">Reissue</button></form>");
            body.append("</td></tr>");
        }
        body.append("</table><nav>");
        String queryString = "?q=" + Encode.forUriComponent(query) + "&amp;page=";
        if (page > 1) body.append("<a href=\"").append(queryString).append(page - 1).append("\">Previous</a> ");
        body.append("Page ").append(page);
        if (results.size() > 200 && page < Integer.MAX_VALUE)
            body.append(" <a href=\"").append(queryString).append(page + 1).append("\">Next</a>");
        body.append("</nav><h2>Grade flags</h2><ul>");
        for (CertificateRepository.GradeFlag flag : certificates(request).gradeFlags()) {
            body.append("<li>").append(h(flag.student())).append(" — ").append(h(flag.title())).append(" — ")
                    .append(h(flag.number())).append(": ").append(h(flag.flag())).append("</li>");
        }
        body.append("</ul><h2>Expiring in the next 60 days</h2><ul>");
        for (CertificateRepository.Certificate c : certificates(request).expiring(LocalDate.now())) {
            body.append("<li>").append(h(c.studentName())).append(" — ").append(h(c.title()))
                    .append(" — ").append(h(c.number())).append(" — ").append(c.expiration()).append("</li>");
        }
        body.append("</ul><h2>Export CSV</h2><form method=\"get\" action=\"")
                .append(h(request.getContextPath())).append("/admin/export\">")
                .append("<label>Course ID <input required type=\"number\" min=\"1\" name=\"course_id\"></label>")
                .append("<label>From completion date <input required type=\"date\" name=\"from\"></label>")
                .append("<label>To completion date <input required type=\"date\" name=\"to\"></label>")
                .append("<button>Export</button></form>");
        render(request, response, session, body.toString());
    }

    private void printCertificate(HttpServletRequest request, HttpServletResponse response)
            throws SQLException, IOException {
        String number = required(request, "number", 36);
        CertificateRepository.PrintableCertificate certificate = certificates(request).findPrintable(number);
        if (certificate == null) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        byte[] pdf = CertificatePdf.withVerification(
                certificate.pdf(), certificate.number(), certificate.verificationCode());
        response.setContentType("application/pdf");
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Content-Disposition", "inline; filename=\"certificate.pdf\"");
        response.setContentLength(pdf.length);
        response.getOutputStream().write(pdf);
    }

    private void exportCertificates(HttpServletRequest request, HttpServletResponse response)
            throws SQLException, IOException {
        try {
            long course = longParameter(request, "course_id");
            LocalDate from = LocalDate.parse(required(request, "from", 10));
            LocalDate to = LocalDate.parse(required(request, "to", 10));
            if (from.isAfter(to)) throw new IllegalArgumentException("Invalid date range");
            List<CertificateRepository.Certificate> values = certificates(request).export(course, from, to);
            response.setHeader("Cache-Control", "no-store");
            response.setHeader("Content-Disposition", "attachment; filename=\"certificates.csv\"");
            response.setContentType("text/csv;charset=UTF-8");
            var out = response.getWriter();
            out.write("name,course,hours,session date,instructor,certificate number,status\r\n");
            LocalDate today = LocalDate.now();
            for (CertificateRepository.Certificate c : values) {
                String status = c.revoked() ? "Revoked" : c.expiration().isBefore(today) ? "Expired" : "Valid";
                out.write(String.join(",", csv(c.studentName()), csv(c.title()), csv(c.hours().toPlainString()),
                        csv(c.completion().toString()), csv(c.instructor()), csv(c.number()), csv(status)) + "\r\n");
            }
        } catch (IllegalArgumentException | java.time.DateTimeException e) {
            page(response, 400, "Invalid export", "Choose a course and valid date range.",
                    request.getContextPath() + "/admin/certificates");
        }
    }

    static String csv(String value) {
        int i = 0;
        while (i < value.length() && (Character.isWhitespace(value.charAt(i)) || Character.isSpaceChar(value.charAt(i))
                || Character.isISOControl(value.charAt(i)) || value.charAt(i) == '\ufeff')) i++;
        if (i > 0 || (i < value.length() && "=+-@".indexOf(value.charAt(i)) >= 0)) value = "'" + value;
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    private void reissue(HttpServletRequest request, HttpServletResponse response, AdminSessionStore.AdminSession session)
            throws SQLException, IOException {
        try {
            String number = required(request, "number", 36);
            if (!certificates(request).reissue(number, session.subject())) {
                page(response, 400, "Cannot reissue", "The certificate must be revoked and not already reissued.",
                        request.getContextPath() + "/admin/certificates");
                return;
            }
            response.sendRedirect(request.getContextPath() + "/admin/certificates");
        } catch (IllegalArgumentException e) {
            page(response, 400, "Invalid reissue", e.getMessage(), request.getContextPath() + "/admin/certificates");
        }
    }

    private void correctTitle(HttpServletRequest request, HttpServletResponse response,
                              AdminSessionStore.AdminSession session) throws SQLException, IOException {
        String number;
        String title;
        String reason;
        try {
            number = required(request, "number", 36);
            title = required(request, "title", 200);
            reason = required(request, "reason", 500);
            if (!"yes".equals(request.getParameter("confirm")))
                throw new IllegalArgumentException("Confirm that the original certificate will be revoked.");
        } catch (IllegalArgumentException e) {
            page(response, 400, "Invalid correction", e.getMessage(), request.getContextPath() + "/admin/certificates");
            return;
        }
        String replacement;
        try {
            replacement = certificates(request).correctTitle(number, title, reason, session.subject());
        } catch (IllegalArgumentException e) {
            page(response, 400, "Invalid correction", e.getMessage(), request.getContextPath() + "/admin/certificates");
            return;
        } catch (IOException e) {
            java.util.logging.Logger.getLogger(AdminServlet.class.getName())
                    .log(java.util.logging.Level.WARNING, "Certificate title correction failed", e);
            page(response, 500, "Correction failed",
                    "The stored certificate could not be corrected. No certificate was revoked.",
                    request.getContextPath() + "/admin/certificates");
            return;
        }
        if (replacement == null) {
            page(response, 400, "Cannot correct", "The certificate was not found or is already revoked.",
                    request.getContextPath() + "/admin/certificates");
            return;
        }
        response.sendRedirect(request.getContextPath() + "/admin/certificates?q="
                + Encode.forUriComponent(replacement));
    }

    private void revoke(HttpServletRequest request, HttpServletResponse response, AdminSessionStore.AdminSession session)
            throws SQLException, IOException {
        try {
            String number = required(request, "number", 36);
            String reason = required(request, "reason", 850);
            if (!certificates(request).revoke(number, reason, session.subject())) {
                page(response, HttpServletResponse.SC_NOT_FOUND, "Certificate not found",
                        "The certificate does not exist or is already revoked.", request.getContextPath() + "/admin/certificates");
                return;
            }
            response.sendRedirect(request.getContextPath() + "/admin/certificates");
        } catch (IllegalArgumentException e) {
            page(response, HttpServletResponse.SC_BAD_REQUEST, "Invalid revocation", e.getMessage(),
                    request.getContextPath() + "/admin/certificates");
        }
    }

    private void render(HttpServletRequest request, HttpServletResponse response,
                        AdminSessionStore.AdminSession session, String body)
            throws IOException {
        String base = request.getContextPath();
        response.setContentType("text/html;charset=UTF-8");
        response.setHeader("Cache-Control", "no-store");
        response.getWriter().write("<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"><title>Admin</title>"
                + "<link rel=\"stylesheet\" href=\"" + h(base) + "/styles.css\"></head><body>"
                + "<header><a href=\"" + h(base) + "/admin\">Admin</a> · "
                + h(session.displayName()) + " · <a href=\"" + h(base) + "/admin/audit\">Audit log</a>"
                + " · <a href=\"" + h(base) + "/admin/branding\">Branding</a>"
                + " · <a href=\"" + h(base) + "/admin/certificates\">Certificates</a>"
                + "<form style=\"display:inline\" method=\"post\" action=\"" + h(base)
                + "/admin/logout\"><input type=\"hidden\" name=\"csrf\" value=\"" + h(session.csrfToken())
                + "\"><button type=\"submit\">Log out</button></form></header><main>" + body + "</main></body></html>");
    }

    private static void input(StringBuilder body, String name, String label, String value) {
        body.append("<label for=\"").append(name).append("\">").append(label).append("</label><input required id=\"")
                .append(name).append("\" name=\"").append(name).append("\" value=\"").append(h(value)).append("\">");
    }

    private static String setting(AdminRepository.CourseSettings value, String property, String fallback) {
        if (value == null) return fallback;
        return switch (property) {
            case "title" -> value.title();
            case "hours" -> value.hours().toPlainString();
            case "instructor" -> value.instructor();
            case "trainerName" -> value.trainerName();
            case "contentSummary" -> value.contentSummary();
            case "trainerQualifications" -> value.trainerQualifications();
            case "cycle" -> value.cycle();
            case "expirationMonths" -> String.valueOf(value.expirationMonths());
            case "minimumScore" -> value.minimumScore().toPlainString();
            default -> fallback;
        };
    }

    private static BigDecimal decimal(HttpServletRequest request, String name, boolean positive) {
        BigDecimal value = new BigDecimal(request.getParameter(name));
        if (positive ? value.compareTo(BigDecimal.ZERO) <= 0 : value.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("Enter a valid " + name.replace('_', ' ') + ".");
        }
        if (value.scale() > 2 || value.compareTo(new BigDecimal("999999.99")) > 0) {
            throw new IllegalArgumentException(name.replace('_', ' ') + " must be at most 999999.99 with 2 decimals.");
        }
        return value;
    }

    private static String required(HttpServletRequest request, String name, int maxLength) {
        String value = request.getParameter(name);
        if (value == null || value.isBlank() || value.length() > maxLength) {
            throw new IllegalArgumentException("Enter a valid " + name.replace('_', ' ') + ".");
        }

        return value.trim();
    }

    private static String optional(HttpServletRequest request, String name, int maxLength) {
        String value = request.getParameter(name);
        if (value == null) return "";
        if (value.length() > maxLength) throw new IllegalArgumentException(name.replace('_', ' ') + " is too long.");
        return value.trim();
    }

    private static long longParameter(HttpServletRequest request, String name) {
        long value = Long.parseLong(request.getParameter(name));
        if (value <= 0) throw new IllegalArgumentException("Invalid " + name.replace('_', ' ') + ".");
        return value;
    }

    private static long courseId(HttpServletRequest request) {
        try {
            String value = request.getParameter("course_id");
            if (value == null) value = request.getParameter("id");
            long id = Long.parseLong(value);
            if (id > 0) return id;
            throw new IllegalArgumentException();
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("A valid course_id is required.");
        }
    }

    private static long numericId(Object value) {
        try {
            long id = Long.parseLong(String.valueOf(value));
            if (id > 0) return id;
        } catch (NumberFormatException ignored) {
            // Invalid external IDs are rejected by the caller's page-level error handling.
        }
        throw new IllegalArgumentException("Canvas returned an invalid ID");
    }

    private static int parsePage(String value) {
        try {
            return Math.max(1, Integer.parseInt(value));
        } catch (NumberFormatException e) {
            return 1;
        }
    }

    private static String text(Object value, String fallback) {
        return value == null ? fallback : String.valueOf(value);
    }

    private static String h(String value) {
        return Encode.forHtml(value == null ? "" : value);
    }

    static void page(HttpServletResponse response, int status, String title, String message, String link)
            throws IOException {
        response.setStatus(status);
        response.setContentType("text/html;charset=UTF-8");
        response.setHeader("Cache-Control", "no-store");
        response.getWriter().write("<!doctype html><html lang=\"en\"><meta charset=\"utf-8\"><title>"
                + h(title) + "</title><body><h1>" + h(title) + "</h1><p>" + h(message)
                + "</p><p><a href=\"" + h(link) + "\">Continue</a></p></body></html>");
    }

    private static <T> T service(HttpServletRequest request, Class<T> type) {
        return type.cast(request.getServletContext().getAttribute(type.getName()));
    }

    private static AdminRepository repository(HttpServletRequest request) {
        return new AdminRepository(service(request, DriverManagerDataSource.class));
    }

    private static CertificateRepository certificates(HttpServletRequest request) {
        return new CertificateRepository(service(request, DriverManagerDataSource.class));
    }
}
