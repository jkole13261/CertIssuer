CREATE TABLE certificate_branding (
    id TINYINT NOT NULL PRIMARY KEY,
    department_name VARCHAR(200) NOT NULL,
    logo MEDIUMBLOB NOT NULL,
    signature MEDIUMBLOB NOT NULL,
    updated_by VARCHAR(255) NOT NULL,
    updated_at DATETIME(6) NOT NULL
) ENGINE=InnoDB;

CREATE TABLE issued_certificates (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    certificate_number CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    course_id BIGINT NOT NULL,
    student_id BIGINT NOT NULL,
    training_cycle VARCHAR(40) NOT NULL,
    student_name VARCHAR(255) NOT NULL,
    certificate_title VARCHAR(200) NOT NULL,
    hours DECIMAL(8,2) NOT NULL,
    instructor_name VARCHAR(200) NOT NULL,
    department_name VARCHAR(200) NOT NULL,
    completion_date DATE NOT NULL,
    expiration_date DATE NOT NULL,
    grader_id BIGINT NULL,
    graded_at DATETIME(6) NULL,
    pdf MEDIUMBLOB NOT NULL,
    issued_at DATETIME(6) NOT NULL,
    revoked_at DATETIME(6) NULL,
    revoked_by VARCHAR(255) NULL,
    revocation_reason VARCHAR(1000) NULL,
    UNIQUE KEY uq_certificate_number (certificate_number),
    UNIQUE KEY uq_certificate_student_course_cycle (student_id, course_id, training_cycle),
    INDEX idx_certificate_course_student (course_id, student_id),
    INDEX idx_certificate_student_name (student_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
