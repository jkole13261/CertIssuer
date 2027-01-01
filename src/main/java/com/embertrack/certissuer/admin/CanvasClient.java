package com.embertrack.certissuer.admin;

import com.embertrack.certissuer.config.AppConfig;
import com.nimbusds.jose.util.JSONArrayUtils;
import com.nimbusds.jose.util.JSONObjectUtils;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class CanvasClient {
    private final AppConfig config;
    private final AlertService alerts;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(8)).build();

    public CanvasClient(AppConfig config) {
        this(config, null);
    }

    public CanvasClient(AppConfig config, AlertService alerts) {
        this.config = config;
        this.alerts = alerts;
    }

    public static final class HttpError extends IOException {
        private final int status;
        public HttpError(int status) {
            super("Canvas API returned HTTP " + status);
            this.status = status;
        }
        public int status() { return status; }
    }

    public List<Map<String, Object>> courses() throws IOException, InterruptedException {
        return getAll(config.get("api_base") + "/accounts/self/courses?per_page=100");
    }

    public Map<String, Object> course(long courseId) throws IOException, InterruptedException {
        return getObject(config.get("api_base") + "/courses/" + courseId);
    }

    public void checkConnection() throws IOException, InterruptedException {
        getObject(config.get("api_base") + "/users/self");
    }

    public List<Map<String, Object>> assignments(long courseId) throws IOException, InterruptedException {
        return getAll(config.get("api_base") + "/courses/" + courseId + "/assignments?per_page=100");
    }

    public List<Map<String, Object>> students(long courseId) throws IOException, InterruptedException {
        return getAll(config.get("api_base") + "/courses/" + courseId
                + "/users?enrollment_type%5B%5D=student&per_page=100");
    }

    public List<Map<String, Object>> moduleProgress(long courseId, long studentId)
            throws IOException, InterruptedException {
        return getAll(config.get("api_base") + "/courses/" + courseId + "/modules?student_id=" + studentId
                + "&include%5B%5D=items&per_page=100");
    }

    public List<Map<String, Object>> submissions(long courseId, long assignmentId)
            throws IOException, InterruptedException {
        return getAll(config.get("api_base") + "/courses/" + courseId + "/assignments/" + assignmentId
                + "/submissions?include%5B%5D=user&per_page=100");
    }

    public Map<String, Object> courseProgress(long courseId, long studentId)
            throws IOException, InterruptedException {
        return getObject(config.get("api_base") + "/courses/" + courseId + "/users/" + studentId + "/progress");
    }

    public Map<String, Object> submission(long courseId, long assignmentId, long studentId)
            throws IOException, InterruptedException {
        return getObject(config.get("api_base") + "/courses/" + courseId + "/assignments/" + assignmentId
                + "/submissions/" + studentId);
    }

    private Map<String, Object> getObject(String url) throws IOException, InterruptedException {
        HttpResponse<String> response = get(url);
        try {
            return JSONObjectUtils.parse(response.body());
        } catch (java.text.ParseException e) {
            throw new IOException("Canvas returned invalid object data", e);
        }
    }

    private List<Map<String, Object>> getAll(String startUrl) throws IOException, InterruptedException {
        String next = startUrl;
        List<Map<String, Object>> values = new ArrayList<>();
        int pages = 0;
        while (next != null) {
            if (++pages > 1000) throw new IOException("Canvas pagination exceeded the safety limit");
            HttpResponse<String> response = get(next);
            final List<Object> list;
            try {
                list = JSONArrayUtils.parse(response.body());
            } catch (java.text.ParseException e) {
                throw new IOException("Canvas returned invalid list data", e);
            }
            for (Object value : list) {
                if (!(value instanceof Map<?, ?> map)) throw new IOException("Canvas returned an invalid list item");
                values.add(stringMap(map));
            }
            next = nextLink(response.headers().allValues("Link"));
        }
        return values;
    }

    private HttpResponse<String> get(String url) throws IOException, InterruptedException {
        URI apiBase = URI.create(config.get("api_base"));
        URI uri = URI.create(url);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || !apiBase.getHost().equalsIgnoreCase(uri.getHost())
                || effectivePort(uri) != effectivePort(apiBase)) {
            throw new IOException("Canvas returned an unsafe URL");
        }
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(java.time.Duration.ofSeconds(15))
                .header("Authorization", "Bearer " + config.get("canvas.api_token"))
                .header("Accept", "application/json").GET().build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            if (response.statusCode() == 401 && alerts != null) {
                alerts.alert("canvas_token", "CertIssuer: Canvas token rejected",
                        "Canvas rejected the configured API token. Check the external configuration.");
            }
            throw new HttpError(response.statusCode());
        }
        return response;
    }

    private static String nextLink(List<String> headers) {
        for (String header : headers) {
            for (String link : header.split(",")) {
                if (link.matches(".*;\\s*rel=\"?next\"?.*")) {
                    int start = link.indexOf('<');
                    int end = link.indexOf('>', start + 1);
                    if (start >= 0 && end > start) return link.substring(start + 1, end);
                }
            }
        }
        return null;
    }

    private static Map<String, Object> stringMap(Map<?, ?> map) {
        java.util.LinkedHashMap<String, Object> result = new java.util.LinkedHashMap<>();
        map.forEach((key, value) -> {
            if (key instanceof String text) result.put(text, value);
        });
        return result;
    }

    private static int effectivePort(URI uri) {
        return uri.getPort() < 0 ? 443 : uri.getPort();
    }
}
