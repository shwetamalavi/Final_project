package edu.pesit.bustracker.service;

import edu.pesit.bustracker.dao.PasswordResetDao;
import edu.pesit.bustracker.dao.PasswordResetDao.ResetOtpRow;
import edu.pesit.bustracker.dao.PasswordResetDao.StudentAccountMatch;
import edu.pesit.bustracker.dao.UserDao;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
public class PasswordResetService {

    public static final int OTP_EXPIRY_SECONDS = 60;
    public static final int RESET_TOKEN_EXPIRY_SECONDS = 300; // 5 minutes
    public static final int MAX_WRONG_ATTEMPTS = 5;
    public static final int MIN_SECONDS_BETWEEN_REQUESTS = 60;
    public static final int MAX_REQUESTS_PER_HOUR = 5;
    // Higher than the per-number limit: a whole college network can share one
    // address.
    public static final int MAX_REQUESTS_PER_IP_HOUR = 30;

    private final PasswordResetDao passwordResetDao;
    private final UserDao userDao;
    private final PasswordService passwordService;
    private final Msg91Verifier msg91Verifier;
    private final SecureRandom secureRandom = new SecureRandom();

    public PasswordResetService(PasswordResetDao passwordResetDao,
            UserDao userDao,
            PasswordService passwordService,
            Msg91Verifier msg91Verifier) {
        this.passwordResetDao = passwordResetDao;
        this.userDao = userDao;
        this.passwordService = passwordService;
        this.msg91Verifier = msg91Verifier;
    }

    public static String normalizeIndianPhone10(String rawPhone) {
        if (rawPhone == null)
            return "";
        String digits = rawPhone.replaceAll("[^0-9]", "");
        if (digits.length() == 12 && digits.startsWith("91")) {
            digits = digits.substring(2);
        } else if (digits.length() == 11 && digits.startsWith("0")) {
            digits = digits.substring(1);
        }
        return digits.length() == 10 ? digits : "";
    }

    public static String sha256Hex(String rawToken) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(rawToken.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public Map<String, Object> sendResetOtp(String rawPhone, String usn, String ipAddress) {
        Map<String, Object> resp = new LinkedHashMap<>();
        String phone10 = normalizeIndianPhone10(rawPhone);
        if (phone10.length() != 10) {
            resp.put("status", 400);
            resp.put("success", false);
            resp.put("error", "Please enter a valid 10-digit mobile number.");
            return resp;
        }

        String safeIp = (ipAddress != null && !ipAddress.isBlank()) ? ipAddress.trim() : "unknown";
        if (safeIp.length() > 64)
            safeIp = safeIp.substring(0, 64);

        List<StudentAccountMatch> candidates = passwordResetDao.findActiveStudentsByPhone10(phone10);
        String cleanUsn = usn != null ? usn.trim().toUpperCase(Locale.ROOT) : "";

        // If several student accounts share the same number, ask for USN before sending
        // OTP
        if (candidates.size() > 1 && cleanUsn.isEmpty()) {
            resp.put("status", 200);
            resp.put("success", false);
            resp.put("requires_usn", true);
            resp.put("error", "Multiple student accounts share this mobile number. Please enter your USN to continue.");
            return resp;
        }

        // Enforce rate limits: max 1 request per 60s and max 5 per hour, per number AND
        // per IP
        if (passwordResetDao.countPhoneRequestsLastSeconds(phone10, MIN_SECONDS_BETWEEN_REQUESTS) >= 1) {
            int retryAfter = Math.max(1,
                    passwordResetDao.secondsUntilPhoneAllowed(phone10, MIN_SECONDS_BETWEEN_REQUESTS));
            resp.put("status", 429);
            resp.put("success", false);
            resp.put("rate_limited", true);
            resp.put("retry_after_seconds", retryAfter);
            resp.put("error", "Please wait " + retryAfter + " seconds before requesting another OTP.");
            return resp;
        }

        if (passwordResetDao.countPhoneRequestsLastSeconds(phone10, 3600) >= MAX_REQUESTS_PER_HOUR) {
            resp.put("status", 429);
            resp.put("success", false);
            resp.put("rate_limited", true);
            resp.put("error", "This mobile number has reached 5 OTP requests in an hour. Please try again later.");
            return resp;
        }

        if (passwordResetDao.countIpRequestsLastSeconds(safeIp, 3600) >= MAX_REQUESTS_PER_IP_HOUR) {
            resp.put("status", 429);
            resp.put("success", false);
            resp.put("rate_limited", true);
            resp.put("error", "Too many OTP requests from this network. Please try again later.");
            return resp;
        }

        if (!msg91Verifier.isConfigured()) {
            System.out.println("[MSG91] MSG91_AUTHKEY is not set. Restart the app from a new window.");
            resp.put("status", 503);
            resp.put("success", false);
            resp.put("error", "OTP service is not configured. Please contact the administrator.");
            return resp;
        }

        passwordResetDao.logOtpRequest(phone10, safeIp);

        StudentAccountMatch target = null;
        if (candidates.size() == 1) {
            if (cleanUsn.isEmpty() || matchesUsnOrId(candidates.get(0), cleanUsn)) {
                target = candidates.get(0);
            }
        } else if (candidates.size() > 1) {
            for (StudentAccountMatch c : candidates) {
                if (matchesUsnOrId(c, cleanUsn)) {
                    target = c;
                    break;
                }
            }
        }

        if (target == null) {
            resp.put("status", 404);
            resp.put("success", false);
            resp.put("error", "No active student account matches this mobile number.");
            return resp;
        }

        // MSG91 generates and sends the OTP. This row only tracks the account and the
        // 60-second limit.
        passwordResetDao.saveNewResetOtp(target.userId, phone10, "MSG91", OTP_EXPIRY_SECONDS);

        resp.put("status", 200);
        resp.put("success", true);
        resp.put("identifier", "91" + phone10);
        resp.put("cooldown_seconds", OTP_EXPIRY_SECONDS);
        return resp;
    }

    private static boolean matchesUsnOrId(StudentAccountMatch m, String upperUsn) {
        if (m == null || upperUsn.isEmpty())
            return false;
        return upperUsn.equalsIgnoreCase(m.usn)
                || upperUsn.equalsIgnoreCase(m.rollNumber)
                || upperUsn.equalsIgnoreCase(m.libraryNumber)
                || upperUsn.equalsIgnoreCase(m.studentIdCode);
    }

    public Map<String, Object> verifyResetOtp(String rawPhone, String rawAccessToken) {
        Map<String, Object> resp = new LinkedHashMap<>();
        String phone10 = normalizeIndianPhone10(rawPhone);
        String accessToken = rawAccessToken != null ? rawAccessToken.trim() : "";

        if (phone10.length() != 10 || accessToken.isEmpty()) {
            resp.put("status", 400);
            resp.put("success", false);
            resp.put("error", "OTP verification data is missing. Please request a new OTP.");
            return resp;
        }

        ResetOtpRow row = passwordResetDao.findLatestPendingOtpByPhone(phone10);
        if (row == null) {
            resp.put("status", 400);
            resp.put("success", false);
            resp.put("error", "Invalid or expired OTP. Please request a new OTP.");
            return resp;
        }

        if (row.otpExpired) {
            resp.put("status", 400);
            resp.put("success", false);
            resp.put("expired", true);
            resp.put("error", "OTP has expired (60-second limit). Please click Resend OTP.");
            return resp;
        }

        String accessHash = sha256Hex(accessToken);
        if (passwordResetDao.isAccessTokenUsed(accessHash)) {
            resp.put("status", 400);
            resp.put("success", false);
            resp.put("error", "OTP could not be verified. Please request a new OTP.");
            return resp;
        }
        if (!msg91Verifier.verifiedFor(accessToken, phone10)) {
            if ("418".equals(msg91Verifier.getLastErrorCode())) {
                resp.put("status", 503);
                resp.put("success", false);
                resp.put("error", "OTP verification blocked by MSG91 IP Security (418). Turn off IP Security or whitelist this server IP in MSG91 Authkey settings.");
                return resp;
            }
            resp.put("status", 400);
            resp.put("success", false);
            resp.put("error", "OTP could not be verified. Please request a new OTP.");
            return resp;
        }
        passwordResetDao.recordAccessToken(row.id, accessHash);

        byte[] tokenBytes = new byte[32];
        secureRandom.nextBytes(tokenBytes);
        String resetToken = Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes);
        String tokenHash = sha256Hex(resetToken);

        passwordResetDao.markOtpVerifiedWithToken(row.id, tokenHash, RESET_TOKEN_EXPIRY_SECONDS);

        resp.put("status", 200);
        resp.put("success", true);
        resp.put("reset_token", resetToken);
        resp.put("expires_in_seconds", RESET_TOKEN_EXPIRY_SECONDS);
        resp.put("message", "OTP verified. Enter your new password within 5 minutes.");
        return resp;
    }

    public Map<String, Object> completePasswordReset(String rawToken, String rawNewPassword,
            String rawConfirmPassword) {
        Map<String, Object> resp = new LinkedHashMap<>();
        String token = rawToken != null ? rawToken.trim() : "";
        // Trim passwords identically to AuthController login handling
        String newPassword = rawNewPassword != null ? rawNewPassword.trim() : "";
        String confirmPassword = rawConfirmPassword != null ? rawConfirmPassword.trim() : "";

        if (token.isEmpty()) {
            resp.put("status", 400);
            resp.put("success", false);
            resp.put("error", "Missing verification token. Please verify your OTP again.");
            return resp;
        }
        if (newPassword.length() < 6) {
            resp.put("status", 400);
            resp.put("success", false);
            resp.put("error", "Password must be at least 6 characters long.");
            return resp;
        }
        if (!newPassword.equals(confirmPassword)) {
            resp.put("status", 400);
            resp.put("success", false);
            resp.put("error", "Passwords do not match.");
            return resp;
        }

        ResetOtpRow row = passwordResetDao.findByResetTokenHash(sha256Hex(token));
        if (row == null || !row.verified || row.used || row.cancelled) {
            resp.put("status", 400);
            resp.put("success", false);
            resp.put("error", "Invalid or already used password reset token. Please request a new OTP.");
            return resp;
        }
        if (row.tokenExpired) {
            resp.put("status", 400);
            resp.put("success", false);
            resp.put("expired", true);
            resp.put("error", "Reset session expired (5-minute limit). Please verify a new OTP.");
            return resp;
        }

        boolean consumed = passwordResetDao.consumeResetTokenAndInvalidateOthers(row.id, row.userId);
        if (!consumed) {
            resp.put("status", 400);
            resp.put("success", false);
            resp.put("error", "Reset token has expired or was already used.");
            return resp;
        }

        String hash = passwordService.hashPassword(newPassword);
        userDao.updatePassword(row.userId, hash);

        resp.put("status", 200);
        resp.put("success", true);
        resp.put("message", "Password reset successful. Please sign in with your new password.");
        return resp;
    }
}