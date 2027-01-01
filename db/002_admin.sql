CREATE TABLE admin_course_settings (
    course_id BIGINT NOT NULL,
    certificate_title VARCHAR(200) NOT NULL,
    hours DECIMAL(8,2) NOT NULL,
    instructor_name VARCHAR(200) NOT NULL,
    training_cycle VARCHAR(40) NOT NULL,
    expiration_months INT NOT NULL,
    online_only BOOLEAN NOT NULL DEFAULT FALSE,
    in_person_assignment_id BIGINT NULL,
    minimum_score DECIMAL(8,2) NOT NULL DEFAULT 0,
    updated_by VARCHAR(255) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (course_id)
) ENGINE=InnoDB;

CREATE TABLE admin_session_dates (
    course_id BIGINT NOT NULL,
    student_id BIGINT NOT NULL,
    session_date DATE NOT NULL,
    entered_by VARCHAR(255) NOT NULL,
    entered_at DATETIME(6) NOT NULL,
    PRIMARY KEY (course_id, student_id),
    INDEX idx_admin_session_dates_course_date (course_id, session_date)
) ENGINE=InnoDB;

CREATE TABLE admin_audit_log (
    id BIGINT NOT NULL AUTO_INCREMENT,
    action VARCHAR(80) NOT NULL,
    course_id BIGINT NULL,
    details VARCHAR(1000) NOT NULL,
    changed_by VARCHAR(255) NOT NULL,
    changed_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    INDEX idx_admin_audit_log_changed_at (changed_at),
    INDEX idx_admin_audit_log_course (course_id)
) ENGINE=InnoDB;
