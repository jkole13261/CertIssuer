package com.embertrack.certissuer.certificate;

import com.embertrack.certissuer.admin.AdminRepository;
import com.embertrack.certissuer.admin.CanvasClient;
import com.embertrack.certissuer.config.DriverManagerDataSource;
import com.embertrack.certissuer.lti.LtiLaunch;
import com.embertrack.certissuer.lti.LtiLaunchServlet;
import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.owasp.encoder.Encode;

import java.io.IOException;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@WebServlet("/certificate")
public final class CertificateServlet extends HttpServlet {
    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException, ServletException {
        response.setHeader("Cache-Control", "no-store");
        HttpSession session = request.getSession(false);
        Object value = session == null ? null : session.getAttribute(LtiLaunchServlet.class.getName() + ".launch");
        if (!(value instanceof LtiLaunch launch)) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        if (!launch.learner()) {
            if (request.getParameter("download") != null) {
                response.sendError(HttpServletResponse.SC_FORBIDDEN);
            } else {
                response.setContentType("text/html;charset=UTF-8");
                response.getWriter().write("<!doctype html><html lang=\"en\"><meta charset=\"utf-8\">"
                        + "<title>Certificate requirements</title><body><h1>Requirements</h1>"
                        + "<ul><li>Not yet: Learner role</li></ul></body></html>");
            }
            return;
        }
        final long courseId;
        final long studentId;
        try {
            courseId = Long.parseLong(launch.canvasCourseId());
            studentId = Long.parseLong(launch.canvasUserId());
            if (courseId <= 0 || studentId <= 0 || launch.name().length() > 255) throw new NumberFormatException();
        } catch (NumberFormatException e) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Invalid Canvas launch identity");
            return;
        }
        DriverManagerDataSource dataSource = (DriverManagerDataSource) getServletContext()
                .getAttribute(DriverManagerDataSource.class.getName());
        CertificateRepository repository = new CertificateRepository(dataSource);
        try {
            String number = request.getParameter("download");
            if (number != null) {
                CertificateRepository.Certificate certificate = repository.findOwned(number, courseId, studentId);
                if (certificate == null || certificate.revoked()) {
                    response.sendError(HttpServletResponse.SC_NOT_FOUND);
                    return;
                }
                response.setContentType("application/pdf");
                response.setHeader("Content-Disposition", "attachment; filename=\"certificate.pdf\"");
                response.getOutputStream().write(CertificatePdf.withVerification(
                        certificate.pdf(), certificate.number(), repository.verificationCode(number)));
                return;
            }
            show(request, response, launch, courseId, studentId, repository, dataSource);
        } catch (SQLException e) {
            throw new ServletException("Certificate data could not be loaded or saved", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ServletException("Canvas request interrupted", e);
        }
    }

    private void show(HttpServletRequest request, HttpServletResponse response, LtiLaunch launch,
                      long courseId, long studentId, CertificateRepository repository, DriverManagerDataSource dataSource)
            throws SQLException, IOException, InterruptedException {
        AdminRepository.CourseSettings settings = new AdminRepository(dataSource).getSettings(courseId);
        CertificateRepository.Certificate current = settings == null ? null
                : repository.findCycle(courseId, studentId, settings.cycle());
        StringBuilder body = new StringBuilder("<h1>Your certificates</h1>");
        if (current == null) {
            CertificateRepository.Branding branding = repository.branding();
            Map<String, Object> progress = null;
            Map<String, Object> submission = null;
            LocalDate sessionDate = null;
            boolean unavailable = false;
            if (settings != null) {
                CanvasClient canvas = (CanvasClient) getServletContext().getAttribute(CanvasClient.class.getName());
                if (!settings.onlineOnly()) sessionDate = repository.sessionDate(courseId, studentId);
                try {
                    progress = canvas.courseProgress(courseId, studentId);
                    if (!settings.onlineOnly() && settings.inPersonAssignmentId() != null) {
                        submission = canvas.submission(courseId, settings.inPersonAssignmentId(), studentId);
                    }
                } catch (IOException e) {
                    unavailable = true;
                }
            }
            Eligibility.Result result = Eligibility.evaluate(settings, branding != null, progress, submission, sessionDate);
            if (!unavailable && result.eligible()) {
                LocalDate completion = result.completionDate();
                CertificateRepository.Certificate draft = new CertificateRepository.Certificate(UUID.randomUUID().toString(),
                        courseId, studentId, settings.cycle(), launch.name(), settings.title(), settings.hours(),
                        settings.instructor(), branding.department(), completion,
                        completion.plusMonths(settings.expirationMonths()), result.graderId(), result.gradedAt(), null,
                        false, null);
                byte[] pdf = CertificatePdf.render(draft, branding, false);
                current = repository.insert(new CertificateRepository.Certificate(draft.number(), courseId, studentId,
                        draft.cycle(), draft.studentName(), draft.title(), draft.hours(), draft.instructor(),
                        draft.department(), draft.completion(), draft.expiration(), draft.graderId(), draft.gradedAt(),
                        pdf, false, null), settings);
            } else {
                body.append("<h2>Requirements</h2><ul>");
                for (Eligibility.Check check : result.checks()) {
                    body.append("<li>").append(check.done() ? "Done: " : "Not yet: ")
                            .append(Encode.forHtml(check.label())).append("</li>");
                }
                body.append("</ul>");
                if (unavailable) body.append("<p>Canvas is unavailable. No certificate was issued; please retry.</p>");
                body.append("<p><a href=\"").append(Encode.forHtmlAttribute(request.getContextPath()))
                        .append("/certificate\">Retry</a></p>");
            }
        }
        List<CertificateRepository.Certificate> certificates = repository.owned(courseId, studentId);
        if (certificates.isEmpty()) body.append("<p>No certificates issued yet.</p>");
        else {
            body.append("<ul>");
            for (CertificateRepository.Certificate certificate : certificates) {
                body.append("<li>").append(Encode.forHtml(certificate.title())).append(" (")
                        .append(Encode.forHtml(certificate.cycle())).append("): ");
                if (certificate.revoked()) body.append("Revoked");
                else body.append("<a href=\"").append(Encode.forHtmlAttribute(request.getContextPath()))
                        .append("/certificate?download=").append(Encode.forUriComponent(certificate.number()))
                        .append("\">Download PDF</a>");
                body.append("</li>");
            }
            body.append("</ul>");
        }
        response.setContentType("text/html;charset=UTF-8");
        response.getWriter().write("<!doctype html><html lang=\"en\"><meta charset=\"utf-8\"><title>Certificates</title>"
                + "<body>" + body + "</body></html>");
    }
}
