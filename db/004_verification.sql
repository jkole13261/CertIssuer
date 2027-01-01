ALTER TABLE issued_certificates
    ADD COLUMN verification_code CHAR(22) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN reissued_from BIGINT NULL,
    ADD COLUMN issuance_root TINYINT GENERATED ALWAYS AS
        (CASE WHEN reissued_from IS NULL THEN 1 ELSE NULL END) STORED,
    ADD COLUMN grade_assignment_id BIGINT NULL,
    ADD COLUMN grade_minimum_score DECIMAL(8,2) NULL,
    ADD COLUMN grade_snapshot BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN grade_flag VARCHAR(255) NULL,
    ADD COLUMN grade_checked_on DATE NULL;

UPDATE issued_certificates SET verification_code=
    REPLACE(REPLACE(REPLACE(TO_BASE64(RANDOM_BYTES(16)), '+', '-'), '/', '_'), '=', '');

ALTER TABLE issued_certificates
    MODIFY verification_code CHAR(22) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    DROP INDEX uq_certificate_student_course_cycle,
    ADD UNIQUE KEY uq_certificate_root (student_id, course_id, training_cycle, issuance_root),
    ADD UNIQUE KEY uq_certificate_verification_code (verification_code),
    ADD UNIQUE KEY uq_certificate_reissued_from (reissued_from),
    ADD CONSTRAINT fk_certificate_reissued_from FOREIGN KEY (reissued_from) REFERENCES issued_certificates(id),
    ADD INDEX idx_certificate_expiration (revoked_at, expiration_date);
