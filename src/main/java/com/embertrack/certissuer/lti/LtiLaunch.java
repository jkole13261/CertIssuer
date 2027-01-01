package com.embertrack.certissuer.lti;

public record LtiLaunch(String name, String canvasUserId, String canvasCourseId, boolean learner)
        implements java.io.Serializable {
}
