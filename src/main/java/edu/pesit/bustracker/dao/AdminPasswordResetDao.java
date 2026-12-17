package edu.pesit.bustracker.dao;

import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class AdminPasswordResetDao {

    private final JdbcTemplate jdbcTemplate;

    public AdminPasswordResetDao(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public static class AdminResetTokenRow {
        public int id;
        public int adminId;
        public Integer userId;
        public String adminName;
        public String adminEmail;
        public boolean used;
        public boolean invalidated;
        public boolean expired;
    }

    public static class AdminEmailChangeRow {
        public int id;
        public int adminId;
        public Integer userId;
        public String adminName;
        public String newEmail;
        public boolean used;
        public boolean invalidated;
        public boolean expired;
    }

    private final RowMapper<AdminResetTokenRow> rowMapper = (rs, rowNum) -> {
        AdminResetTokenRow r = new AdminResetTokenRow();
        r.id = rs.getInt("id");
        r.adminId = rs.getInt("admin_id");
        int uid = rs.getInt("user_id");
        r.userId = rs.wasNull() ? null : uid;
        r.adminName = rs.getString("name");
        r.adminEmail = rs.getString("email");
        r.used = rs.getBoolean("used");
        r.invalidated = rs.getBoolean("invalidated");
        r.expired = rs.getBoolean("expired");
        return r;
    };

    public int countRequestsForIdentifierLastSeconds(String identifierKey, int seconds) {
        Integer cnt = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM admin_password_reset_rate_limits WHERE identifier_key = ? AND requested_at >= DATE_SUB(NOW(), INTERVAL ? SECOND)",
                Integer.class, identifierKey, seconds);
        return cnt != null ? cnt : 0;
    }

    public int countRequestsForIpLastSeconds(String ipAddress, int seconds) {
        Integer cnt = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM admin_password_reset_rate_limits WHERE ip_address = ? AND requested_at >= DATE_SUB(NOW(), INTERVAL ? SECOND)",
                Integer.class, ipAddress, seconds);
        return cnt != null ? cnt : 0;
    }

    public void logRateLimitAttempt(String identifierKey, String ipAddress) {
        jdbcTemplate.update(
                "INSERT INTO admin_password_reset_rate_limits (identifier_key, ip_address, requested_at) VALUES (?, ?, NOW())",
                identifierKey, ipAddress);
    }

    @Transactional
    public void createResetToken(int adminId, String tokenHash, int expirySeconds) {
        jdbcTemplate.update(
                "UPDATE admin_password_reset_tokens SET invalidated = TRUE WHERE admin_id = ? AND used = FALSE AND invalidated = FALSE",
                adminId);
        jdbcTemplate.update("""
            INSERT INTO admin_password_reset_tokens
                (admin_id, token_hash, used, invalidated, expires_at, created_at)
            VALUES (?, ?, FALSE, FALSE, DATE_ADD(NOW(), INTERVAL ? SECOND), NOW())
        """, adminId, tokenHash, expirySeconds);
    }

    public AdminResetTokenRow findByTokenHash(String tokenHash) {
        String sql = """
            SELECT t.id, t.admin_id, a.user_id, a.name, a.email,
                   t.used, t.invalidated, (t.expires_at < NOW()) AS expired
            FROM admin_password_reset_tokens t
            JOIN admins a ON a.admin_id = t.admin_id
            WHERE t.token_hash = ?
            ORDER BY t.id DESC LIMIT 1
        """;
        try {
            return jdbcTemplate.queryForObject(sql, rowMapper, tokenHash);
        } catch (EmptyResultDataAccessException e) {
            return null;
        }
    }

    @Transactional
    public boolean consumeTokenAndResetPassword(int tokenId, int adminId, Integer userId, String newPasswordHash) {
        int updated = jdbcTemplate.update("""
            UPDATE admin_password_reset_tokens
            SET used = TRUE, used_at = NOW()
            WHERE id = ? AND used = FALSE AND invalidated = FALSE AND expires_at >= NOW()
        """, tokenId);
        if (updated != 1) {
            return false;
        }

        jdbcTemplate.update(
                "UPDATE admin_password_reset_tokens SET invalidated = TRUE WHERE admin_id = ? AND id <> ? AND used = FALSE",
                adminId, tokenId);

        jdbcTemplate.update(
                "UPDATE admins SET password_hash = ?, session_version = COALESCE(session_version, 1) + 1 WHERE admin_id = ?",
                newPasswordHash, adminId);

        if (userId != null) {
            jdbcTemplate.update("UPDATE users SET password_hash = ? WHERE id = ?", newPasswordHash, userId);
        }
        return true;
    }

    private final RowMapper<AdminEmailChangeRow> emailChangeRowMapper = (rs, rowNum) -> {
        AdminEmailChangeRow r = new AdminEmailChangeRow();
        r.id = rs.getInt("id");
        r.adminId = rs.getInt("admin_id");
        int uid = rs.getInt("user_id");
        r.userId = rs.wasNull() ? null : uid;
        r.adminName = rs.getString("name");
        r.newEmail = rs.getString("new_email");
        r.used = rs.getBoolean("used");
        r.invalidated = rs.getBoolean("invalidated");
        r.expired = rs.getBoolean("expired");
        return r;
    };

    @Transactional
    public void createEmailChangeToken(int adminId, String newEmail, String tokenHash, int expirySeconds) {
        jdbcTemplate.update(
                "UPDATE admin_email_change_tokens SET invalidated = TRUE WHERE admin_id = ? AND used = FALSE AND invalidated = FALSE",
                adminId);
        jdbcTemplate.update("""
            INSERT INTO admin_email_change_tokens
                (admin_id, new_email, token_hash, used, invalidated, expires_at, created_at)
            VALUES (?, ?, ?, FALSE, FALSE, DATE_ADD(NOW(), INTERVAL ? SECOND), NOW())
        """, adminId, newEmail, tokenHash, expirySeconds);
    }

    public AdminEmailChangeRow findEmailChangeByTokenHash(String tokenHash) {
        String sql = """
            SELECT t.id, t.admin_id, a.user_id, a.name, t.new_email,
                   t.used, t.invalidated, (t.expires_at < NOW()) AS expired
            FROM admin_email_change_tokens t
            JOIN admins a ON a.admin_id = t.admin_id
            WHERE t.token_hash = ?
            ORDER BY t.id DESC LIMIT 1
        """;
        try {
            return jdbcTemplate.queryForObject(sql, emailChangeRowMapper, tokenHash);
        } catch (EmptyResultDataAccessException e) {
            return null;
        }
    }

    @Transactional
    public boolean consumeEmailChangeToken(int tokenId, int adminId, Integer userId, String newEmail) {
        int updated = jdbcTemplate.update("""
            UPDATE admin_email_change_tokens
            SET used = TRUE, used_at = NOW()
            WHERE id = ? AND used = FALSE AND invalidated = FALSE AND expires_at >= NOW()
        """, tokenId);
        if (updated != 1) {
            return false;
        }
        jdbcTemplate.update(
                "UPDATE admin_email_change_tokens SET invalidated = TRUE WHERE admin_id = ? AND id <> ? AND used = FALSE",
                adminId, tokenId);
        jdbcTemplate.update("UPDATE admins SET email = ? WHERE admin_id = ?", newEmail, adminId);
        if (userId != null) {
            jdbcTemplate.update("UPDATE users SET email = ? WHERE id = ?", newEmail, userId);
        }
        return true;
    }
}
