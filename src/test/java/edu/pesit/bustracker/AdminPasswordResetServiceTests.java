package edu.pesit.bustracker;

import edu.pesit.bustracker.dao.AdminAccountDao;
import edu.pesit.bustracker.dao.AdminPasswordResetDao;
import edu.pesit.bustracker.model.AdminAccount;
import edu.pesit.bustracker.service.AdminPasswordResetService;
import edu.pesit.bustracker.service.PasswordService;
import jakarta.mail.Address;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.Message;
import jakarta.mail.Multipart;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class AdminPasswordResetServiceTests {

    @Autowired private AdminAccountDao adminAccountDao;
    @Autowired private AdminPasswordResetDao resetDao;
    @Autowired private PasswordService passwordService;
    @Autowired private JdbcTemplate jdbcTemplate;

    private AdminAccount createApprovedAdmin(String name, String email) {
        AdminAccount pending = adminAccountDao.registerPendingAdmin(
                name, email, "9876543210", "CSE", passwordService.hashPassword("InitialPass1"));
        Integer superId = jdbcTemplate.queryForObject(
                "SELECT admin_id FROM admins WHERE role = 'SUPER_ADMIN' ORDER BY admin_id ASC LIMIT 1",
                Integer.class);
        adminAccountDao.approveAdmin(pending.getAdminId(), superId != null ? superId : pending.getAdminId());
        return adminAccountDao.findById(pending.getAdminId());
    }

    private AdminPasswordResetService buildService(List<MimeMessage> sent, RuntimeException sendFailure) {
        JavaMailSenderImpl sender = new JavaMailSenderImpl() {
            @Override
            public MimeMessage createMimeMessage() {
                return new MimeMessage(Session.getInstance(new Properties()));
            }
            @Override
            public void send(MimeMessage mimeMessage) {
                if (sendFailure != null) {
                    throw sendFailure;
                }
                sent.add(mimeMessage);
            }
        };
        AdminPasswordResetService svc = new AdminPasswordResetService(adminAccountDao, resetDao, passwordService, sender) {
            @Override
            protected JavaMailSender buildMailSender(MailSettings cfg) {
                return sender;
            }
            @Override
            protected void dispatchAsync(Runnable task) {
                task.run();
            }
        };
        ReflectionTestUtils.setField(svc, "mailHost", "smtp.gmail.com");
        ReflectionTestUtils.setField(svc, "mailPort", 587);
        ReflectionTestUtils.setField(svc, "mailUsername", "mailer@transitx.org");
        ReflectionTestUtils.setField(svc, "mailPassword", "app-pass-1234");
        ReflectionTestUtils.setField(svc, "mailFrom", "mailer@transitx.org");
        ReflectionTestUtils.setField(svc, "configuredSupportEmail", "helpdesk@transitx.org");
        ReflectionTestUtils.setField(svc, "configuredAppUrl", "https://transitx.org");
        return svc;
    }

    private static void collectPartText(Object content, StringBuilder sb) throws Exception {
        if (content instanceof String s) {
            sb.append(s).append("\n");
        } else if (content instanceof Multipart mp) {
            for (int i = 0; i < mp.getCount(); i++) {
                collectPartText(mp.getBodyPart(i).getContent(), sb);
            }
        }
    }

    private static String extractToken(MimeMessage msg) throws Exception {
        msg.saveChanges();
        StringBuilder sb = new StringBuilder();
        collectPartText(msg.getContent(), sb);
        Matcher m = Pattern.compile("token=([A-Za-z0-9_\\-%]+)").matcher(sb.toString());
        assertTrue(m.find());
        return URLDecoder.decode(m.group(1), StandardCharsets.UTF_8);
    }

    @Test
    void unknownAccountReturnsGenericMessageWithoutSendingEmail() {
        List<MimeMessage> sent = new ArrayList<>();
        AdminPasswordResetService svc = buildService(sent, null);

        Map<String, Object> resp = svc.requestReset("nobody@unknown-org.edu", "10.0.0.5");
        assertEquals(200, resp.get("status"));
        assertEquals(true, resp.get("success"));
        assertEquals(AdminPasswordResetService.GENERIC_REQUEST_MESSAGE, resp.get("message"));
        assertTrue(sent.isEmpty());
    }

    @Test
    void validAccountSendsToStoredEmailOnlyWithTransitxSenderAndReplyTo() throws Exception {
        AdminAccount admin = createApprovedAdmin("Org Admin", "real.admin@org.edu");
        List<MimeMessage> sent = new ArrayList<>();
        AdminPasswordResetService svc = buildService(sent, null);

        // Look up by username so typed text != stored email
        Map<String, Object> resp = svc.requestReset("  " + admin.getUsername().toUpperCase() + "  ", "10.0.0.6");
        assertEquals(200, resp.get("status"));
        assertEquals(AdminPasswordResetService.GENERIC_REQUEST_MESSAGE, resp.get("message"));
        assertEquals(1, sent.size());

        MimeMessage msg = sent.get(0);
        Address[] recipients = msg.getRecipients(Message.RecipientType.TO);
        assertNotNull(recipients);
        assertEquals("real.admin@org.edu", recipients[0].toString());
        assertTrue(msg.getFrom()[0].toString().contains("TransitX"));
        assertEquals("helpdesk@transitx.org", msg.getReplyTo()[0].toString());

        StringBuilder body = new StringBuilder();
        msg.saveChanges();
        collectPartText(msg.getContent(), body);
        assertTrue(body.toString().contains("https://transitx.org/reset-password?token="));
        assertTrue(body.toString().contains("30 minutes"));
    }

    @Test
    void expiredTokenIsRejected() throws Exception {
        AdminAccount admin = createApprovedAdmin("Expired Token Admin", "expired.admin@org.edu");
        List<MimeMessage> sent = new ArrayList<>();
        AdminPasswordResetService svc = buildService(sent, null);

        svc.requestReset(admin.getEmail(), "10.0.0.7");
        String token = extractToken(sent.get(0));
        assertTrue(svc.isTokenValid(token));

        jdbcTemplate.update(
                "UPDATE admin_password_reset_tokens SET expires_at = DATE_SUB(NOW(), INTERVAL 31 MINUTE) WHERE token_hash = ?",
                AdminPasswordResetService.sha256Hex(token));

        assertFalse(svc.isTokenValid(token));
        Map<String, Object> resetResp = svc.resetPassword(token, "StrongPass9", "StrongPass9");
        assertEquals(400, resetResp.get("status"));
        assertEquals(true, resetResp.get("invalid_token"));
    }

    @Test
    void reusedTokenIsRejectedAfterFirstSuccessfulReset() throws Exception {
        AdminAccount admin = createApprovedAdmin("Reuse Token Admin", "reuse.admin@org.edu");
        List<MimeMessage> sent = new ArrayList<>();
        AdminPasswordResetService svc = buildService(sent, null);

        svc.requestReset(admin.getEmail(), "10.0.0.8");
        String token = extractToken(sent.get(0));

        Map<String, Object> first = svc.resetPassword(token, "StrongPass9", "StrongPass9");
        assertEquals(200, first.get("status"));
        assertEquals(true, first.get("success"));

        Map<String, Object> second = svc.resetPassword(token, "AnotherPass9", "AnotherPass9");
        assertEquals(400, second.get("status"));
        assertEquals(false, second.get("success"));
        assertEquals(true, second.get("invalid_token"));
    }

    @Test
    void startupWarningLogsWithoutSecretAndAsyncAuthFailureLogsCause() {
        AdminPasswordResetService unconfigured = new AdminPasswordResetService(adminAccountDao, resetDao, passwordService, null);
        ReflectionTestUtils.setField(unconfigured, "mailHost", "smtp.gmail.com");
        ReflectionTestUtils.setField(unconfigured, "mailUsername", "");
        ReflectionTestUtils.setField(unconfigured, "mailPassword", "");

        PrintStream origOut = System.out;
        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        System.setOut(new PrintStream(outBuf));
        try {
            unconfigured.warnIfSmtpMissingOnStartup();
        } finally {
            System.setOut(origOut);
        }
        assertTrue(outBuf.toString().contains("SMTP_USER or SMTP_PASS is empty"));

        AdminAccount admin = createApprovedAdmin("Auth Fail Admin", "authfail@org.edu");
        AdminPasswordResetService failing = buildService(
                new ArrayList<>(),
                new MailAuthenticationException(new AuthenticationFailedException("535-5.7.8 Username and Password not accepted")));

        PrintStream origErr = System.err;
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        System.setErr(new PrintStream(errBuf));
        try {
            Map<String, Object> resp = failing.requestReset(admin.getEmail(), "10.0.0.9");
            assertEquals(200, resp.get("status"));
            assertEquals(AdminPasswordResetService.GENERIC_REQUEST_MESSAGE, resp.get("message"));
        } finally {
            System.setErr(origErr);
        }
        assertTrue(errBuf.toString().contains("535-5.7.8"));
    }
}
