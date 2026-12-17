package edu.pesit.bustracker.service;

import edu.pesit.bustracker.dao.AdminAccountDao;
import edu.pesit.bustracker.dao.AdminPasswordResetDao;
import edu.pesit.bustracker.dao.AdminPasswordResetDao.AdminEmailChangeRow;
import edu.pesit.bustracker.dao.AdminPasswordResetDao.AdminResetTokenRow;
import edu.pesit.bustracker.model.AdminAccount;
import jakarta.annotation.PostConstruct;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

@Service
public class AdminPasswordResetService {

    public static final int TOKEN_EXPIRY_MINUTES = 30;
    public static final int TOKEN_EXPIRY_SECONDS = TOKEN_EXPIRY_MINUTES * 60;
    public static final int RATE_LIMIT_WINDOW_SECONDS = 60 * 60; // 1 hour
    public static final int RATE_LIMIT_MAX_REQUESTS = 5;
    public static final String GENERIC_REQUEST_MESSAGE = "If an account exists, a reset link has been sent.";
    public static final String INVALID_TOKEN_MESSAGE = "This reset link is invalid or has expired";

    private static final Pattern HAS_LETTER = Pattern.compile("[A-Za-z]");
    private static final Pattern HAS_DIGIT = Pattern.compile("[0-9]");
    private static final Pattern EMAIL_PATTERN = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final Path PASSWORD_ENV_FILE = Paths.get("password.env");
    private static final Path DOT_ENV_FILE = Paths.get(".env");
    private static final Path MAIL_ENV_FILE = Paths.get(".transitx_mail.env");

    protected record MailSettings(String host, int port, String username, String password, String fromAddress, String supportEmail) {
        public boolean isConfigured() {
            return host != null && !host.isBlank()
                    && username != null && !username.isBlank()
                    && password != null && !password.isBlank();
        }
    }

    private final AdminAccountDao adminAccountDao;
    private final AdminPasswordResetDao resetDao;
    private final PasswordService passwordService;
    private final JavaMailSender springMailSender;
    private final SecureRandom secureRandom = new SecureRandom();

    @Value("${spring.mail.host:}")
    private String mailHost;

    @Value("${spring.mail.port:587}")
    private int mailPort;

    @Value("${spring.mail.username:}")
    private String mailUsername;

    @Value("${spring.mail.password:}")
    private String mailPassword;

    @Value("${app.mail.from:}")
    private String mailFrom;

    @Value("${app.support-email:}")
    private String configuredSupportEmail;

    @Value("${app.base-url:}")
    private String configuredBaseUrl;

    @Value("${app.url:}")
    private String configuredAppUrl;

    public AdminPasswordResetService(AdminAccountDao adminAccountDao,
                                     AdminPasswordResetDao resetDao,
                                     PasswordService passwordService,
                                     @Autowired(required = false) JavaMailSender springMailSender) {
        this.adminAccountDao = adminAccountDao;
        this.resetDao = resetDao;
        this.passwordService = passwordService;
        this.springMailSender = springMailSender;
    }

    @PostConstruct
    public void warnIfSmtpMissingOnStartup() {
        MailSettings cfg = loadMailSettings();
        if (cfg.username().isBlank() || cfg.password().isBlank()) {
            System.out.println("[TransitX Mail WARN] SMTP_USER or SMTP_PASS is empty (passwordConfigured="
                    + !cfg.password().isBlank() + "). Admin password reset and email verification emails will not be delivered until configured in environment, .env, or password.env.");
        } else {
            System.out.println("[TransitX Mail] System-wide SMTP ready: host=" + cfg.host()
                    + " port=" + cfg.port() + " user=" + cfg.username()
                    + " from=" + cfg.fromAddress()
                    + (cfg.supportEmail().isBlank() ? "" : " replyTo=" + cfg.supportEmail()));
        }
    }

    public static String sha256Hex(String raw) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public static String validateNewPassword(String newPassword, String confirmPassword) {
        String pwd = newPassword != null ? newPassword : "";
        String confirm = confirmPassword != null ? confirmPassword : "";
        if (pwd.length() < 8) {
            return "Password must be at least 8 characters long.";
        }
        if (!HAS_LETTER.matcher(pwd).find() || !HAS_DIGIT.matcher(pwd).find()) {
            return "Password must include at least one letter and one number.";
        }
        if (!pwd.equals(confirm)) {
            return "Passwords do not match.";
        }
        return null;
    }

    public Map<String, Object> requestReset(String rawIdentifier, String clientIp) {
        Map<String, Object> resp = new LinkedHashMap<>();
        String identifier = rawIdentifier != null ? rawIdentifier.trim() : "";
        String safeIp = (clientIp != null && !clientIp.isBlank()) ? clientIp.trim() : "unknown";
        if (safeIp.length() > 64) safeIp = safeIp.substring(0, 64);

        System.out.println("[AdminReset] 1/5 Request received: identifier='" + identifier + "', ip=" + safeIp);

        if (identifier.isEmpty()) {
            resp.put("status", 400);
            resp.put("success", false);
            resp.put("error", "Please enter your admin email or username.");
            return resp;
        }

        String normalizedId = identifier.toLowerCase(Locale.ROOT);
        if (normalizedId.length() > 160) normalizedId = normalizedId.substring(0, 160);

        if (resetDao.countRequestsForIpLastSeconds(safeIp, RATE_LIMIT_WINDOW_SECONDS) >= RATE_LIMIT_MAX_REQUESTS
                || resetDao.countRequestsForIdentifierLastSeconds(normalizedId, RATE_LIMIT_WINDOW_SECONDS) >= RATE_LIMIT_MAX_REQUESTS) {
            System.out.println("[AdminReset] Rate limit exceeded: identifier='" + normalizedId + "', ip=" + safeIp);
            resp.put("status", 429);
            resp.put("success", false);
            resp.put("error", "Too many password reset requests. Please wait before trying again.");
            return resp;
        }

        resetDao.logRateLimitAttempt(normalizedId, safeIp);

        AdminAccount admin = adminAccountDao.findByEmailOrUsername(identifier);
        if (admin == null) {
            System.out.println("[AdminReset] 2/5 Admin lookup: NOT_FOUND for identifier='" + identifier + "'");
        } else if (!"APPROVED".equalsIgnoreCase(admin.getApprovalStatus()) || !Boolean.TRUE.equals(admin.getActiveStatus())) {
            System.out.println("[AdminReset] 2/5 Admin lookup: FOUND adminId=" + admin.getAdminId()
                    + ", email=" + admin.getEmail()
                    + ", approvalStatus=" + admin.getApprovalStatus()
                    + ", active=" + admin.getActiveStatus()
                    + " -> SKIPPED (not approved/active)");
        } else if (admin.getEmail() == null || admin.getEmail().isBlank()) {
            System.err.println("[AdminReset] 2/5 Admin lookup: FOUND adminId=" + admin.getAdminId()
                    + " but stored email is empty -> SKIPPED");
        } else {
            // Recipient is ALWAYS the email stored on the admin record, never the typed text
            String recipientEmail = admin.getEmail().trim();
            System.out.println("[AdminReset] 2/5 Admin lookup: FOUND adminId=" + admin.getAdminId()
                    + ", storedEmail=" + recipientEmail);

            String rawToken = generateSecureToken();
            resetDao.createResetToken(admin.getAdminId(), sha256Hex(rawToken), TOKEN_EXPIRY_SECONDS);
            System.out.println("[AdminReset] 3/5 Reset token hash saved for adminId=" + admin.getAdminId()
                    + " (expires in " + TOKEN_EXPIRY_MINUTES + " minutes)");

            String resetUrl = resolveAppUrl() + "/reset-password?token=" + URLEncoder.encode(rawToken, StandardCharsets.UTF_8);
            String adminName = admin.getName();
            dispatchAsync(() -> sendResetEmail(recipientEmail, adminName, resetUrl));
        }

        resp.put("status", 200);
        resp.put("success", true);
        resp.put("message", GENERIC_REQUEST_MESSAGE);
        return resp;
    }

    public boolean isTokenValid(String rawToken) {
        String clean = rawToken != null ? rawToken.trim() : "";
        if (clean.isEmpty()) return false;
        AdminResetTokenRow row = resetDao.findByTokenHash(sha256Hex(clean));
        return row != null && !row.used && !row.invalidated && !row.expired;
    }

    public Map<String, Object> resetPassword(String rawToken, String newPassword, String confirmPassword) {
        Map<String, Object> resp = new LinkedHashMap<>();
        String cleanToken = rawToken != null ? rawToken.trim() : "";
        if (cleanToken.isEmpty()) {
            resp.put("status", 400);
            resp.put("success", false);
            resp.put("invalid_token", true);
            resp.put("error", INVALID_TOKEN_MESSAGE);
            return resp;
        }

        AdminResetTokenRow row = resetDao.findByTokenHash(sha256Hex(cleanToken));
        if (row == null || row.used || row.invalidated || row.expired) {
            resp.put("status", 400);
            resp.put("success", false);
            resp.put("invalid_token", true);
            resp.put("error", INVALID_TOKEN_MESSAGE);
            return resp;
        }

        String pwdError = validateNewPassword(newPassword, confirmPassword);
        if (pwdError != null) {
            resp.put("status", 400);
            resp.put("success", false);
            resp.put("error", pwdError);
            return resp;
        }

        String hash = passwordService.hashPassword(newPassword);
        boolean consumed = resetDao.consumeTokenAndResetPassword(row.id, row.adminId, row.userId, hash);
        if (!consumed) {
            resp.put("status", 400);
            resp.put("success", false);
            resp.put("invalid_token", true);
            resp.put("error", INVALID_TOKEN_MESSAGE);
            return resp;
        }

        dispatchAsync(() -> sendConfirmationEmail(row.adminEmail, row.adminName));

        resp.put("status", 200);
        resp.put("success", true);
        resp.put("message", "Password updated successfully");
        return resp;
    }

    public Map<String, Object> requestEmailChange(AdminAccount admin, String currentPassword, String rawNewEmail) {
        Map<String, Object> resp = new LinkedHashMap<>();
        if (admin == null) {
            resp.put("status", 401);
            resp.put("success", false);
            resp.put("error", "Admin authentication required.");
            return resp;
        }
        String pwd = currentPassword != null ? currentPassword.trim() : "";
        String newEmail = rawNewEmail != null ? rawNewEmail.trim().toLowerCase(Locale.ROOT) : "";

        if (pwd.isEmpty() || !passwordService.matches(pwd, admin.getPasswordHash())) {
            resp.put("status", 400);
            resp.put("success", false);
            resp.put("error", "Current password is incorrect.");
            return resp;
        }
        if (newEmail.isEmpty() || !EMAIL_PATTERN.matcher(newEmail).matches()) {
            resp.put("status", 400);
            resp.put("success", false);
            resp.put("error", "Please enter a valid email address.");
            return resp;
        }
        if (admin.getEmail() != null && newEmail.equalsIgnoreCase(admin.getEmail().trim())) {
            resp.put("status", 400);
            resp.put("success", false);
            resp.put("error", "The new email is the same as your current email.");
            return resp;
        }
        if (adminAccountDao.emailExistsForOtherAccount(newEmail, admin.getAdminId(), admin.getUserId())) {
            resp.put("status", 400);
            resp.put("success", false);
            resp.put("error", "This email address is already used by another account.");
            return resp;
        }

        String rawToken = generateSecureToken();
        resetDao.createEmailChangeToken(admin.getAdminId(), newEmail, sha256Hex(rawToken), TOKEN_EXPIRY_SECONDS);
        String verifyUrl = resolveAppUrl() + "/admin/verify-email?token=" + URLEncoder.encode(rawToken, StandardCharsets.UTF_8);

        String adminName = admin.getName();
        dispatchAsync(() -> sendEmailVerificationLink(newEmail, adminName, verifyUrl));

        resp.put("status", 200);
        resp.put("success", true);
        resp.put("message", "A confirmation link has been sent to " + newEmail + ". Click it within 30 minutes to complete the update.");
        return resp;
    }

    public Map<String, Object> confirmEmailChange(String rawToken) {
        Map<String, Object> resp = new LinkedHashMap<>();
        String cleanToken = rawToken != null ? rawToken.trim() : "";
        if (cleanToken.isEmpty()) {
            resp.put("success", false);
            resp.put("error", "This email confirmation link is invalid or has expired.");
            return resp;
        }

        AdminEmailChangeRow row = resetDao.findEmailChangeByTokenHash(sha256Hex(cleanToken));
        if (row == null || row.used || row.invalidated || row.expired) {
            resp.put("success", false);
            resp.put("error", "This email confirmation link is invalid or has expired.");
            return resp;
        }
        if (adminAccountDao.emailExistsForOtherAccount(row.newEmail, row.adminId, row.userId)) {
            resp.put("success", false);
            resp.put("error", "This email address is no longer available.");
            return resp;
        }

        boolean consumed = resetDao.consumeEmailChangeToken(row.id, row.adminId, row.userId, row.newEmail);
        if (!consumed) {
            resp.put("success", false);
            resp.put("error", "This email confirmation link is invalid or has expired.");
            return resp;
        }

        resp.put("success", true);
        resp.put("email", row.newEmail);
        resp.put("message", "Your admin email has been verified and updated to " + row.newEmail + ".");
        return resp;
    }

    private String generateSecureToken() {
        byte[] tokenBytes = new byte[32];
        secureRandom.nextBytes(tokenBytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes);
    }

    /** Builds links strictly from configured APP_URL (never from HTTP Host headers). */
    public String resolveAppUrl() {
        Map<String, String> fileEnv = loadEnvFiles();
        String chosen = firstNonBlank(
                System.getenv("APP_URL"),
                System.getenv("APP_BASE_URL"),
                fileEnv.get("APP_URL"),
                fileEnv.get("APP_BASE_URL"),
                configuredAppUrl,
                configuredBaseUrl
        );
        chosen = chosen.replaceAll("/+$", "");
        if (chosen.isEmpty()) {
            return "http://localhost:5000";
        }
        if (chosen.startsWith("http://") && !isLocalhostUrl(chosen)) {
            return "https://" + chosen.substring("http://".length());
        }
        if (!chosen.startsWith("http://") && !chosen.startsWith("https://")) {
            return "https://" + chosen;
        }
        return chosen;
    }

    private static boolean isLocalhostUrl(String url) {
        String lower = url.toLowerCase(Locale.ROOT);
        return lower.startsWith("http://localhost") || lower.startsWith("http://127.0.0.1");
    }

    private Map<String, String> loadEnvFiles() {
        Map<String, String> values = new LinkedHashMap<>();
        readEnvFileInto(MAIL_ENV_FILE, values);
        readEnvFileInto(DOT_ENV_FILE, values);
        readEnvFileInto(PASSWORD_ENV_FILE, values);
        return values;
    }

    private static void readEnvFileInto(Path file, Map<String, String> target) {
        if (file == null || !Files.exists(file)) return;
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#") || !trimmed.contains("=")) continue;
                int eq = trimmed.indexOf('=');
                String k = trimmed.substring(0, eq).trim();
                String v = trimmed.substring(eq + 1).trim();
                if ((v.startsWith("\"") && v.endsWith("\"") && v.length() >= 2)
                        || (v.startsWith("'") && v.endsWith("'") && v.length() >= 2)) {
                    v = v.substring(1, v.length() - 1).trim();
                }
                if (!k.isEmpty() && !v.isEmpty()) {
                    target.put(k, v);
                }
            }
        } catch (IOException e) {
            System.err.println("[TransitX Mail] Failed to read env file " + file + ": " + e.getMessage());
        }
    }

    protected MailSettings loadMailSettings() {
        Map<String, String> fileEnv = loadEnvFiles();

        String host = trim(mailHost);
        int port = mailPort > 0 ? mailPort : 587;
        String user = trim(mailUsername);
        String pass = trim(mailPassword);
        String from = trim(mailFrom);
        String supportEmail = trim(configuredSupportEmail);

        String fileHost = firstNonBlank(fileEnv.get("SMTP_HOST"), fileEnv.get("MAIL_HOST"), fileEnv.get("SPRING_MAIL_HOST"));
        String filePort = firstNonBlank(fileEnv.get("SMTP_PORT"), fileEnv.get("MAIL_PORT"), fileEnv.get("SPRING_MAIL_PORT"));
        String fileUser = firstNonBlank(fileEnv.get("SMTP_USER"), fileEnv.get("MAIL_USERNAME"), fileEnv.get("SPRING_MAIL_USERNAME"));
        String filePass = firstNonBlank(fileEnv.get("SMTP_PASS"), fileEnv.get("SMTP_PASSWORD"), fileEnv.get("MAIL_PASSWORD"), fileEnv.get("SPRING_MAIL_PASSWORD"));
        String fileFrom = firstNonBlank(fileEnv.get("MAIL_FROM"), fileEnv.get("SMTP_FROM"));
        String fileSupport = firstNonBlank(fileEnv.get("SUPPORT_EMAIL"));

        if (!fileHost.isEmpty()) host = fileHost;
        if (!filePort.isEmpty()) {
            try { port = Integer.parseInt(filePort); } catch (NumberFormatException ignored) {}
        }
        if (!fileUser.isEmpty()) user = fileUser;
        if (!filePass.isEmpty()) pass = filePass;
        if (!fileFrom.isEmpty()) from = fileFrom;
        if (!fileSupport.isEmpty()) supportEmail = fileSupport;

        String envHost = firstNonBlank(System.getenv("SMTP_HOST"), System.getenv("MAIL_HOST"), System.getenv("SPRING_MAIL_HOST"));
        String envPort = firstNonBlank(System.getenv("SMTP_PORT"), System.getenv("MAIL_PORT"), System.getenv("SPRING_MAIL_PORT"));
        String envUser = firstNonBlank(System.getenv("SMTP_USER"), System.getenv("MAIL_USERNAME"), System.getenv("SPRING_MAIL_USERNAME"));
        String envPass = firstNonBlank(System.getenv("SMTP_PASS"), System.getenv("SMTP_PASSWORD"), System.getenv("MAIL_PASSWORD"), System.getenv("SPRING_MAIL_PASSWORD"));
        String envFrom = firstNonBlank(System.getenv("MAIL_FROM"), System.getenv("SMTP_FROM"));
        String envSupport = firstNonBlank(System.getenv("SUPPORT_EMAIL"));

        if (!envHost.isEmpty()) host = envHost;
        if (!envPort.isEmpty()) {
            try { port = Integer.parseInt(envPort); } catch (NumberFormatException ignored) {}
        }
        if (!envUser.isEmpty()) user = envUser;
        if (!envPass.isEmpty()) pass = envPass;
        if (!envFrom.isEmpty()) from = envFrom;
        if (!envSupport.isEmpty()) supportEmail = envSupport;

        if (host.isEmpty() && !user.isEmpty() && !pass.isEmpty()) {
            host = "smtp.gmail.com";
        }
        if ("smtp.gmail.com".equalsIgnoreCase(host) && !pass.isEmpty()) {
            pass = pass.replaceAll("\\s+", "");
        }
        if (from.isEmpty()) {
            from = user;
        }
        return new MailSettings(host, port, user, pass, from, supportEmail);
    }

    protected JavaMailSender buildMailSender(MailSettings cfg) {
        if (cfg.isConfigured()) {
            JavaMailSenderImpl impl = new JavaMailSenderImpl();
            impl.setHost(cfg.host());
            impl.setPort(cfg.port());
            impl.setUsername(cfg.username());
            impl.setPassword(cfg.password());
            impl.setDefaultEncoding(StandardCharsets.UTF_8.name());

            Properties props = impl.getJavaMailProperties();
            props.put("mail.transport.protocol", "smtp");
            props.put("mail.smtp.auth", "true");
            props.put("mail.smtp.starttls.enable", "true");
            props.put("mail.smtp.starttls.required", "true");
            props.put("mail.smtp.ssl.trust", cfg.host());
            props.put("mail.smtp.connectiontimeout", "8000");
            props.put("mail.smtp.timeout", "8000");
            props.put("mail.smtp.writetimeout", "8000");
            return impl;
        }
        if (springMailSender != null
                && mailHost != null && !mailHost.isBlank()
                && mailUsername != null && !mailUsername.isBlank()
                && mailPassword != null && !mailPassword.isBlank()) {
            return springMailSender;
        }
        return null;
    }

    protected void dispatchAsync(Runnable task) {
        CompletableFuture.runAsync(task);
    }

    private void sendHtmlAndTextEmail(String recipientEmail, String subject, String plainText, String htmlBody) {
        MailSettings cfg = loadMailSettings();
        JavaMailSender sender = buildMailSender(cfg);
        if (sender == null) {
            System.err.println("[AdminReset] 4/5 Email send SKIPPED for " + recipientEmail
                    + ": SMTP is not configured (missing SMTP_USER / SMTP_PASS in environment, password.env, or .env)");
            return;
        }

        System.out.println("[AdminReset] 4/5 Attempting to send email to " + recipientEmail
                + " via host=" + cfg.host() + " port=" + cfg.port()
                + " user=" + cfg.username() + " from=\"TransitX\" <" + cfg.fromAddress() + ">"
                + (cfg.supportEmail().isBlank() ? "" : " replyTo=" + cfg.supportEmail()));

        try {
            MimeMessage mime = sender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(mime, true, StandardCharsets.UTF_8.name());
            if (!cfg.fromAddress().isBlank()) {
                helper.setFrom(cfg.fromAddress(), "TransitX");
            }
            if (!cfg.supportEmail().isBlank()) {
                helper.setReplyTo(cfg.supportEmail());
            }
            helper.setTo(recipientEmail);
            helper.setSubject(subject);
            helper.setText(plainText, htmlBody);
            sender.send(mime);
            System.out.println("[AdminReset] 5/5 Email ACCEPTED by SMTP server for " + recipientEmail);
        } catch (AuthenticationFailedException ex) {
            System.err.println("[AdminReset] 5/5 Email FAILED (SMTP authentication error — check SMTP_USER/SMTP_PASS) for "
                    + recipientEmail + ": " + ex.getMessage());
            ex.printStackTrace(System.err);
        } catch (MessagingException | MailException ex) {
            Throwable root = ex.getCause() != null ? ex.getCause() : ex;
            String label = root instanceof AuthenticationFailedException
                    ? "SMTP authentication error — check SMTP_USER/SMTP_PASS"
                    : root.getClass().getSimpleName();
            System.err.println("[AdminReset] 5/5 Email FAILED (" + label + ") for "
                    + recipientEmail + ": " + ex.getMessage());
            ex.printStackTrace(System.err);
        } catch (Exception ex) {
            System.err.println("[AdminReset] 5/5 Email FAILED (" + ex.getClass().getSimpleName() + ") for "
                    + recipientEmail + ": " + ex.getMessage());
            ex.printStackTrace(System.err);
        }
    }

    private void sendResetEmail(String recipientEmail, String adminName, String resetUrl) {
        String safeName = (adminName != null && !adminName.isBlank()) ? adminName.trim() : "Admin";
        String plainText = "Hello " + safeName + ",\n\n"
                + "We received a request to reset your TransitX Admin password.\n"
                + "Open the link below within " + TOKEN_EXPIRY_MINUTES + " minutes to set a new password:\n\n"
                + resetUrl + "\n\n"
                + "This link expires in " + TOKEN_EXPIRY_MINUTES + " minutes.\n"
                + "If you didn't request this, you can safely ignore this email.\n";

        String escapedName = escapeHtml(safeName);
        String escapedUrl = escapeHtml(resetUrl);
        String htmlBody = """
            <div style="font-family:Arial,sans-serif;max-width:520px;margin:0 auto;padding:24px;border:1px solid #e2e8f0;border-radius:12px;color:#0f172a;">
                <h2 style="margin:0 0 12px;color:#1e3a8a;">Reset your TransitX Admin password</h2>
                <p style="margin:0 0 14px;line-height:1.5;">Hello %s,</p>
                <p style="margin:0 0 18px;line-height:1.5;">We received a request to reset your Admin password. Click the button below to set a new password:</p>
                <p style="margin:0 0 20px;">
                    <a href="%s" style="display:inline-block;padding:12px 22px;background:#1e3a8a;color:#ffffff;text-decoration:none;border-radius:9999px;font-weight:700;">Reset Password</a>
                </p>
                <p style="margin:0 0 10px;font-size:13px;color:#475569;">Or copy and paste this link into your browser:<br>
                    <a href="%s" style="color:#0266cc;word-break:break-all;">%s</a>
                </p>
                <p style="margin:14px 0 6px;font-size:13px;color:#475569;"><strong>This link expires in %d minutes.</strong></p>
                <p style="margin:0;font-size:13px;color:#64748b;">If you didn't request this, you can safely ignore this email.</p>
            </div>
            """.formatted(escapedName, escapedUrl, escapedUrl, escapedUrl, TOKEN_EXPIRY_MINUTES);

        sendHtmlAndTextEmail(recipientEmail, "TransitX Admin Password Reset", plainText, htmlBody);
    }

    private void sendConfirmationEmail(String recipientEmail, String adminName) {
        if (recipientEmail == null || recipientEmail.isBlank()) return;
        String safeName = (adminName != null && !adminName.isBlank()) ? adminName.trim() : "Admin";
        String plainText = "Hello " + safeName + ",\n\n"
                + "Your password was changed.\n"
                + "All existing admin sessions have been signed out.\n\n"
                + "If you didn't request this, contact support immediately.\n";
        String htmlBody = """
            <div style="font-family:Arial,sans-serif;max-width:520px;margin:0 auto;padding:24px;border:1px solid #e2e8f0;border-radius:12px;color:#0f172a;">
                <h2 style="margin:0 0 12px;color:#1e3a8a;">Your password was changed</h2>
                <p style="margin:0 0 14px;line-height:1.5;">Hello %s,</p>
                <p style="margin:0 0 12px;line-height:1.5;">Your TransitX Admin password was changed and all existing admin sessions were signed out.</p>
                <p style="margin:0;font-size:13px;color:#64748b;">If you didn't make this change, contact your administrator immediately.</p>
            </div>
            """.formatted(escapeHtml(safeName));
        sendHtmlAndTextEmail(recipientEmail, "Your password was changed", plainText, htmlBody);
    }

    private void sendEmailVerificationLink(String newEmail, String adminName, String verifyUrl) {
        String safeName = (adminName != null && !adminName.isBlank()) ? adminName.trim() : "Admin";
        String plainText = "Hello " + safeName + ",\n\n"
                + "Please confirm your new TransitX Admin email address by opening the link below within "
                + TOKEN_EXPIRY_MINUTES + " minutes:\n\n"
                + verifyUrl + "\n\n"
                + "If you didn't request this change, you can safely ignore this email.\n";
        String escapedUrl = escapeHtml(verifyUrl);
        String htmlBody = """
            <div style="font-family:Arial,sans-serif;max-width:520px;margin:0 auto;padding:24px;border:1px solid #e2e8f0;border-radius:12px;color:#0f172a;">
                <h2 style="margin:0 0 12px;color:#1e3a8a;">Confirm your new TransitX Admin email</h2>
                <p style="margin:0 0 14px;line-height:1.5;">Hello %s,</p>
                <p style="margin:0 0 18px;line-height:1.5;">Click the button below within %d minutes to verify and save this email address on your TransitX Admin profile:</p>
                <p style="margin:0 0 20px;">
                    <a href="%s" style="display:inline-block;padding:12px 22px;background:#1e3a8a;color:#ffffff;text-decoration:none;border-radius:9999px;font-weight:700;">Confirm Email Address</a>
                </p>
                <p style="margin:0 0 10px;font-size:13px;color:#475569;">Or copy this link:<br>
                    <a href="%s" style="color:#0266cc;word-break:break-all;">%s</a>
                </p>
                <p style="margin:0;font-size:13px;color:#64748b;">If you didn't request this, you can safely ignore this email.</p>
            </div>
            """.formatted(escapeHtml(safeName), TOKEN_EXPIRY_MINUTES, escapedUrl, escapedUrl, escapedUrl);
        sendHtmlAndTextEmail(newEmail, "Confirm your TransitX Admin email", plainText, htmlBody);
    }

    private static String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    private static String firstNonBlank(String... values) {
        if (values == null) return "";
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return "";
    }
}
