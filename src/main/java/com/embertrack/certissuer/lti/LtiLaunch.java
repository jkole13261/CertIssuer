package com.embertrack.certissuer.lti;

public record LtiLaunch(String name, String canvasUserId, String canvasCourseId)
        implements java.io.Serializable {
}
