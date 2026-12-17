-- Migration: Ensure admins.email, session_version, password reset tokens,
-- rate limits, and admin email-change verification tokens exist.

ALTER TABLE admins
    ADD COLUMN IF NOT EXISTS email VARCHAR(120) NOT NULL AFTER name,
    ADD COLUMN IF NOT EXISTS session_version INT NOT NULL DEFAULT 1 AFTER active_status;

CREATE TABLE IF NOT EXISTS admin_password_reset_tokens (
    id INT AUTO_INCREMENT PRIMARY KEY,
    admin_id INT NOT NULL,
    token_hash CHAR(64) NOT NULL,
    used BOOLEAN NOT NULL DEFAULT FALSE,
    invalidated BOOLEAN NOT NULL DEFAULT FALSE,
    expires_at TIMESTAMP NOT NULL,
    used_at TIMESTAMP NULL,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_aprt_hash (token_hash),
    INDEX idx_aprt_admin (admin_id, used, invalidated),
    CONSTRAINT fk_aprt_admin FOREIGN KEY (admin_id)
        REFERENCES admins(admin_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS admin_password_reset_rate_limits (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    identifier_key VARCHAR(160) NOT NULL,
    ip_address VARCHAR(64) NOT NULL,
    requested_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_aprr_id_time (identifier_key, requested_at DESC),
    INDEX idx_aprr_ip_time (ip_address, requested_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS admin_email_change_tokens (
    id INT AUTO_INCREMENT PRIMARY KEY,
    admin_id INT NOT NULL,
    new_email VARCHAR(120) NOT NULL,
    token_hash CHAR(64) NOT NULL,
    used BOOLEAN NOT NULL DEFAULT FALSE,
    invalidated BOOLEAN NOT NULL DEFAULT FALSE,
    expires_at TIMESTAMP NOT NULL,
    used_at TIMESTAMP NULL,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_aect_hash (token_hash),
    INDEX idx_aect_admin (admin_id, used, invalidated),
    CONSTRAINT fk_aect_admin FOREIGN KEY (admin_id)
        REFERENCES admins(admin_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
