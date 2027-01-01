ALTER TABLE admin_course_settings
    ADD COLUMN content_summary TEXT NULL,
    ADD COLUMN trainer_name VARCHAR(200) NOT NULL DEFAULT '',
    ADD COLUMN trainer_qualifications TEXT NULL;

UPDATE admin_course_settings SET content_summary='', trainer_qualifications='';
ALTER TABLE admin_course_settings
    MODIFY content_summary TEXT NOT NULL,
    MODIFY trainer_qualifications TEXT NOT NULL;

CREATE TABLE class_sessions (
    course_id BIGINT NOT NULL,
    session_date DATE NOT NULL,
    course_name VARCHAR(200) NOT NULL,
    hours DECIMAL(8,2) NOT NULL,
    content_summary TEXT NOT NULL,
    trainer_name VARCHAR(200) NOT NULL,
    trainer_qualifications TEXT NOT NULL,
    PRIMARY KEY (course_id, session_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE attendee_job_titles (
    student_id BIGINT NOT NULL PRIMARY KEY,
    job_title VARCHAR(200) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE class_attendees (
    course_id BIGINT NOT NULL,
    session_date DATE NOT NULL,
    student_id BIGINT NOT NULL,
    student_name VARCHAR(255) NOT NULL,
    job_title VARCHAR(200) NOT NULL,
    in_person_result VARCHAR(255) NOT NULL,
    PRIMARY KEY (course_id, session_date, student_id),
    FOREIGN KEY (course_id, session_date) REFERENCES class_sessions(course_id, session_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE alert_daily (
    problem_key VARCHAR(100) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    alert_date DATE NOT NULL,
    PRIMARY KEY (problem_key, alert_date)
) ENGINE=InnoDB;

CREATE TABLE canvas_monitor_status (
    id TINYINT NOT NULL PRIMARY KEY,
    last_success DATETIME(6) NULL,
    last_completed_on DATE NULL
) ENGINE=InnoDB;

INSERT INTO class_sessions
    (course_id, session_date, course_name, hours, content_summary, trainer_name, trainer_qualifications)
SELECT DISTINCT d.course_id, d.session_date, COALESCE(s.certificate_title, CONCAT('Course ', d.course_id)),
       COALESCE(s.hours, 0), COALESCE(s.content_summary, ''), COALESCE(s.trainer_name, ''),
       COALESCE(s.trainer_qualifications, '')
FROM admin_session_dates d LEFT JOIN admin_course_settings s ON s.course_id=d.course_id;

INSERT INTO class_attendees
    (course_id, session_date, student_id, student_name, job_title, in_person_result)
SELECT d.course_id, d.session_date, d.student_id,
       COALESCE((SELECT c.student_name FROM issued_certificates c
                 WHERE c.course_id=d.course_id AND c.student_id=d.student_id
                   AND c.completion_date=d.session_date ORDER BY c.id DESC LIMIT 1),
                CONCAT('Student ', d.student_id)), '', ''
FROM admin_session_dates d
JOIN class_sessions s ON s.course_id=d.course_id AND s.session_date=d.session_date;
