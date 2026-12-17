package edu.pesit.bustracker.dao;

import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Repository
public class PasswordResetDao {

    private final JdbcTemplate jdbcTemplate;

    public PasswordResetDao(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public static class StudentAccountMatch {
        public Integer userId;
        public String rollNumber;
        public String usn;
        public String libraryNumber;
        public String studentIdCode;
    }

    public static class ResetOtpRow {
        public Integer id;
        public Integer userId;
        public String phone10;
        public String otpHash;
        public int wrongAttempts;
        public boolean used;
        public boolean cancelled;
        public boolean verified;
        public boolean otpExpired;
        public boolean tokenExpired;
    }

    private final RowMapper<ResetOtpRow> otpRowMapper = (rs, rowNum) -> {
        ResetOtpRow row = new ResetOtpRow();
        row.id = rs.getInt("id");
        row.userId = rs.getInt("user_id");
        row.phone10 = rs.getString("phone10");
        row.otpHash = rs.getString("otp_hash");
        row.wrongAttempts = rs.getInt("wrong_attempts");
        row.used = rs.getBoolean("used");
        row.cancelled = rs.getBoolean("cancelled");
        row.verified = rs.getBoolean("verified");
        row.otpExpired = rs.getBoolean("otp_expired");
        row.tokenExpired = rs.getBoolean("token_expired");
        return row;
    };

    public List<StudentAccountMatch> findActiveStudentsByPhone10(String phone10) {
        String sql = """
            SELECT u.id AS user_id,
                   s.roll_number,
                   o.usn,
                   o.library_number,
                   o.student_id AS student_id_code
            FROM users u
            JOIN students s ON s.user_id = u.id
            LEFT JOIN student_registrations sr ON sr.user_id = u.id
            LEFT JOIN official_college_students o ON o.id = sr.official_student_id
            WHERE LOWER(u.role) = 'student'
              AND u.is_active = TRUE
              AND RIGHT(
                    REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(COALESCE(NULLIF(TRIM(s.phone), ''), o.phone, ''), '+', ''), '-', ''), ' ', ''), '(', ''), ')', ''),
                    10
                  ) = ?
            ORDER BY u.id ASC
        """;

        List<Map<String, Object>> raw = jdbcTemplate.queryForList(sql, phone10);
        Map<Integer, StudentAccountMatch> dedup = new LinkedHashMap<>();
        for (Map<String, Object> r : raw) {
            Integer uid = ((Number) r.get("user_id")).intValue();
            if (!dedup.containsKey(uid)) {
                StudentAccountMatch m = new StudentAccountMatch();
                m.userId = uid;
                m.rollNumber = r.get("roll_number") != null ? String.valueOf(r.get("roll_number")) : null;
                m.usn = r.get("usn") != null ? String.valueOf(r.get("usn")) : null;
                m.libraryNumber = r.get("library_number") != null ? String.valueOf(r.get("library_number")) : null;
                m.studentIdCode = r.get("student_id_code") != null ? String.valueOf(r.get("student_id_code")) : null;
                dedup.put(uid, m);
            }
        }
        return new ArrayList<>(dedup.values());
    }

    public int countPhoneRequestsLastSeconds(String phone10, int seconds) {
        Integer cnt = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM otp_rate_limits WHERE phone10 = ? AND requested_at >= DATE_SUB(NOW(), INTERVAL ? SECOND)",
                Integer.class, phone10, seconds);
        return cnt != null ? cnt : 0;
    }

    public int countIpRequestsLastSeconds(String ipAddress, int seconds) {
        Integer cnt = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM otp_rate_limits WHERE ip_address = ? AND requested_at >= DATE_SUB(NOW(), INTERVAL ? SECOND)",
                Integer.class, ipAddress, seconds);
        return cnt != null ? cnt : 0;
    }

    public int secondsUntilPhoneAllowed(String phone10, int windowSeconds) {
        Integer secs = jdbcTemplate.queryForObject(
                "SELECT COALESCE(MAX(GREATEST(1, ? - TIMESTAMPDIFF(SECOND, requested_at, NOW()))), 0) "
                        + "FROM otp_rate_limits WHERE phone10 = ? AND requested_at >= DATE_SUB(NOW(), INTERVAL ? SECOND)",
                Integer.class, windowSeconds, phone10, windowSeconds);
        return secs != null ? secs : 0;
    }

    public int secondsUntilIpAllowed(String ipAddress, int windowSeconds) {
        Integer secs = jdbcTemplate.queryForObject(
                "SELECT COALESCE(MAX(GREATEST(1, ? - TIMESTAMPDIFF(SECOND, requested_at, NOW()))), 0) "
                        + "FROM otp_rate_limits WHERE ip_address = ? AND requested_at >= DATE_SUB(NOW(), INTERVAL ? SECOND)",
                Integer.class, windowSeconds, ipAddress, windowSeconds);
        return secs != null ? secs : 0;
    }

    public void logOtpRequest(String phone10, String ipAddress) {
        jdbcTemplate.update(
                "INSERT INTO otp_rate_limits (phone10, ip_address, requested_at) VALUES (?, ?, NOW())",
                phone10, ipAddress);
    }

    @Transactional
    public void saveNewResetOtp(int userId, String phone10, String otpHash, int expirySeconds) {
        // Any newly requested OTP immediately cancels prior active OTPs for this phone / user
        jdbcTemplate.update(
                "UPDATE student_password_reset_otps SET cancelled = TRUE WHERE (phone10 = ? OR user_id = ?) AND used = FALSE AND cancelled = FALSE",
                phone10, userId);

        jdbcTemplate.update("""
            INSERT INTO student_password_reset_otps
                (user_id, phone10, otp_hash, wrong_attempts, used, cancelled, verified, expires_at, created_at)
            VALUES (?, ?, ?, 0, FALSE, FALSE, FALSE, DATE_ADD(NOW(), INTERVAL ? SECOND), NOW())
        """, userId, phone10, otpHash, expirySeconds);
    }

    public ResetOtpRow findLatestPendingOtpByPhone(String phone10) {
        String sql = """
            SELECT *,
                   (expires_at < NOW()) AS otp_expired,
                   (reset_token_expires_at IS NOT NULL AND reset_token_expires_at < NOW()) AS token_expired
            FROM student_password_reset_otps
            WHERE phone10 = ? AND cancelled = FALSE AND used = FALSE AND verified = FALSE
            ORDER BY id DESC LIMIT 1
        """;
        try {
            return jdbcTemplate.queryForObject(sql, otpRowMapper, phone10);
        } catch (EmptyResultDataAccessException e) {
            return null;
        }
    }

    public int incrementWrongAttemptsAndMaybeCancel(int otpRowId, int maxAttempts) {
        jdbcTemplate.update(
                "UPDATE student_password_reset_otps SET wrong_attempts = wrong_attempts + 1 WHERE id = ?",
                otpRowId);
        Integer updated = jdbcTemplate.queryForObject(
                "SELECT wrong_attempts FROM student_password_reset_otps WHERE id = ?",
                Integer.class, otpRowId);
        int count = updated != null ? updated : 1;
        if (count >= maxAttempts) {
            jdbcTemplate.update(
                    "UPDATE student_password_reset_otps SET cancelled = TRUE WHERE id = ?",
                    otpRowId);
        }
        return count;
    }

    public void markOtpVerifiedWithToken(int otpRowId, String resetTokenHash, int tokenExpirySeconds) {
        jdbcTemplate.update("""
            UPDATE student_password_reset_otps
            SET verified = TRUE,
                reset_token_hash = ?,
                reset_token_expires_at = DATE_ADD(NOW(), INTERVAL ? SECOND)
            WHERE id = ? AND cancelled = FALSE AND used = FALSE
        """, resetTokenHash, tokenExpirySeconds, otpRowId);
    }

    public boolean isAccessTokenUsed(String tokenHash) {
        Integer cnt = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM student_password_reset_otps WHERE otp_hash = ?",
                Integer.class, tokenHash);
        return cnt != null && cnt > 0;
    }

    public void recordAccessToken(int otpRowId, String tokenHash) {
        jdbcTemplate.update("UPDATE student_password_reset_otps SET otp_hash = ? WHERE id = ?",
                tokenHash, otpRowId);
    }

    public ResetOtpRow findByResetTokenHash(String tokenHash) {
        String sql = """
            SELECT *,
                   (expires_at < NOW()) AS otp_expired,
                   (reset_token_expires_at IS NULL OR reset_token_expires_at < NOW()) AS token_expired
            FROM student_password_reset_otps
            WHERE reset_token_hash = ?
            ORDER BY id DESC LIMIT 1
        """;
        try {
            return jdbcTemplate.queryForObject(sql, otpRowMapper, tokenHash);
        } catch (EmptyResultDataAccessException e) {
            return null;
        }
    }

    @Transactional
    public boolean consumeResetTokenAndInvalidateOthers(int otpRowId, int userId) {
        int updated = jdbcTemplate.update("""
            UPDATE student_password_reset_otps
            SET used = TRUE
            WHERE id = ?
              AND verified = TRUE
              AND used = FALSE
              AND cancelled = FALSE
              AND reset_token_expires_at >= NOW()
        """, otpRowId);
        if (updated == 1) {
            jdbcTemplate.update(
                    "UPDATE student_password_reset_otps SET cancelled = TRUE WHERE user_id = ? AND id <> ? AND used = FALSE",
                    userId, otpRowId);
            return true;
        }
        return false;
    }
}
