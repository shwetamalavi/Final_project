package edu.pesit.bustracker;

import edu.pesit.bustracker.controller.AdminPasswordResetController;
import edu.pesit.bustracker.dao.AdminAccountDao;
import edu.pesit.bustracker.dao.AdminPasswordResetDao;
import edu.pesit.bustracker.dao.UserDao;
import edu.pesit.bustracker.model.AdminAccount;
import edu.pesit.bustracker.service.AdminAuthService;
import edu.pesit.bustracker.service.AdminPasswordResetService;
import edu.pesit.bustracker.service.PasswordService;
import jakarta.mail.Multipart;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AdminPasswordResetTests {

    @Autowired private MockMvc mockMvc;
    @Autowired private AdminAccountDao adminAccountDao;
    @Autowired private AdminPasswordResetDao resetDao;
    @Autowired private AdminAuthService adminAuthService;
    @Autowired private AdminPasswordResetService resetService;
    @Autowired private PasswordService passwordService;
    @Autowired private UserDao userDao;
    @Autowired private JdbcTemplate jdbcTemplate;

    private AdminAccount createApprovedAdmin(String name, String email) {
        AdminAccount pending = adminAccountDao.registerPendingAdmin(
                name, email, "9876543210", "CSE", passwordService.hashPassword("OldAdmin123"));
        Integer superId = jdbcTemplate.queryForObject(
                "SELECT admin_id FROM admins WHERE role = 'SUPER_ADMIN' ORDER BY admin_id ASC LIMIT 1",
                Integer.class);
        adminAccountDao.approveAdmin(pending.getAdminId(), superId != null ? superId : pending.getAdminId());
        return adminAccountDao.findById(pending.getAdminId());
    }

    private MockHttpSession sessionWithCsrf() throws Exception {
        MvcResult res = mockMvc.perform(get("/login")).andExpect(status().isOk()).andReturn();
        return (MockHttpSession) res.getRequest().getSession(false);
    }

    private static void collectPartText(Object content, StringBuilder sb) throws Exception {
        if (content instanceof String s) {
            sb.append(s).append("\n");
        } else if (content instanceof Multipart mp) {
            for (int i = 0; i < mp.getCount(); i++) {
                collectPartText(mp.getBodyPart(i).getContent(), sb);
            }
        } else if (content != null) {
            sb.append(content).append("\n");
        }
    }

    private static String extractBodyText(MimeMessage msg) throws Exception {
        msg.saveChanges();
        StringBuilder sb = new StringBuilder();
        collectPartText(msg.getContent(), sb);
        return sb.toString();
    }

    private static String extractTokenFromEmail(MimeMessage msg) throws Exception {
        String body = extractBodyText(msg);
        Matcher m = Pattern.compile("token=([A-Za-z0-9_\\-%]+)").matcher(body);
        assertTrue(m.find(), "Expected reset token in email body");
        return URLDecoder.decode(m.group(1), StandardCharsets.UTF_8);
    }

    private AdminPasswordResetService createSyncMailCapturingService(List<MimeMessage> sentMessages) {
        JavaMailSenderImpl fakeSender = new JavaMailSenderImpl() {
            @Override
            public MimeMessage createMimeMessage() {
                return new MimeMessage(Session.getInstance(new Properties()));
            }
            @Override
            public void send(MimeMessage mimeMessage) {
                sentMessages.add(mimeMessage);
            }
        };
        AdminPasswordResetService svc = new AdminPasswordResetService(adminAccountDao, resetDao, passwordService, fakeSender) {
            @Override
            protected JavaMailSender buildMailSender(MailSettings cfg) {
                return fakeSender;
            }
            @Override
            protected void dispatchAsync(Runnable task) {
                task.run();
            }
        };
        ReflectionTestUtils.setField(svc, "mailHost", "smtp.gmail.com");
        ReflectionTestUtils.setField(svc, "mailPort", 587);
        ReflectionTestUtils.setField(svc, "mailUsername", "noreply@transitx.org");
        ReflectionTestUtils.setField(svc, "mailPassword", "test-app-password");
        ReflectionTestUtils.setField(svc, "mailFrom", "noreply@transitx.org");
        ReflectionTestUtils.setField(svc, "configuredSupportEmail", "support@transitx.org");
        ReflectionTestUtils.setField(svc, "configuredAppUrl", "https://transitx.example.com");
        return svc;
    }

    @Test
    void loginPageIncludesAdminForgotPasswordAndCsrfWithoutChangingStudentOrDriver() throws Exception {
        MvcResult res = mockMvc.perform(get("/login")).andExpect(status().isOk()).andReturn();
        String html = res.getResponse().getContentAsString();
        assertTrue(html.contains("id=\"adminForgotPasswordModal\""));
        assertTrue(html.contains("Reset your password"));
        assertTrue(html.contains("Send reset link"));
        assertTrue(html.contains("id=\"forgotPasswordModal\""));
        assertTrue(html.contains("id=\"driverLoginForm\""));
    }

    @Test
    void forgotPasswordRequiresCsrfAndReturnsGenericNonEnumeratingMessage() throws Exception {
        MockHttpSession session = sessionWithCsrf();
        String csrf = (String) session.getAttribute(AdminPasswordResetController.SESSION_ADMIN_CSRF_TOKEN);
        assertNotNull(csrf);

        mockMvc.perform(post("/admin/forgot-password")
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"identifier\":\"unknown@pesitm.edu\"}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/admin/forgot-password")
                        .session(session)
                        .header("X-CSRF-Token", csrf)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"identifier\":\"unknown@pesitm.edu\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.message").value(AdminPasswordResetService.GENERIC_REQUEST_MESSAGE));

        AdminAccount admin = createApprovedAdmin("Test Reset Admin", "admreset1@pesitm.edu");
        mockMvc.perform(post("/admin/forgot-password")
                        .session(session)
                        .header("X-CSRF-Token", csrf)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"identifier\":\"  " + admin.getUsername().toUpperCase() + "  \"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.message").value(AdminPasswordResetService.GENERIC_REQUEST_MESSAGE));
    }

    @Test
    void fullFlowTestsValidInvalidExpiredReusedTokensAndSessionInvalidation() throws Exception {
        AdminAccount admin = createApprovedAdmin("Full Flow Admin", "admreset2@pesitm.edu");

        // Sign in with old password to create an existing active admin session
        MvcResult loginRes = mockMvc.perform(post("/login")
                        .param("username", admin.getEmail())
                        .param("password", "OldAdmin123")
                        .param("login_role_hint", "admin"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/admin/dashboard"))
                .andReturn();
        MockHttpSession existingAdminSession = (MockHttpSession) loginRes.getRequest().getSession(false);
        assertNotNull(adminAuthService.requireActiveAdmin(existingAdminSession));

        List<MimeMessage> sentEmails = new ArrayList<>();
        AdminPasswordResetService mailSvc = createSyncMailCapturingService(sentEmails);

        mailSvc.requestReset("  ADMRESET2@PESITM.EDU ", "10.10.0.1");
        assertEquals(1, sentEmails.size());
        String firstToken = extractTokenFromEmail(sentEmails.get(0));
        String firstBody = extractBodyText(sentEmails.get(0));
        assertTrue(firstBody.contains("https://transitx.example.com/reset-password?token="));
        assertTrue(firstBody.contains("30 minutes"));

        // Requesting a second reset invalidates the first token
        mailSvc.requestReset(admin.getUsername(), "10.10.0.1");
        assertEquals(2, sentEmails.size());
        String secondToken = extractTokenFromEmail(sentEmails.get(1));
        assertFalse(resetService.isTokenValid(firstToken));
        assertTrue(resetService.isTokenValid(secondToken));

        // Invalid/superseded token renders error
        mockMvc.perform(get("/reset-password").param("token", firstToken))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("This reset link is invalid or has expired")));

        // Valid second token resets password via /reset-password
        MvcResult pageRes = mockMvc.perform(get("/reset-password").param("token", secondToken))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("id=\"resetPasswordForm\"")))
                .andReturn();
        MockHttpSession resetSession = (MockHttpSession) pageRes.getRequest().getSession(false);
        String resetCsrf = (String) resetSession.getAttribute(AdminPasswordResetController.SESSION_ADMIN_CSRF_TOKEN);

        mockMvc.perform(post("/reset-password")
                        .session(resetSession)
                        .header("X-CSRF-Token", resetCsrf)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + secondToken + "\",\"new_password\":\"NewAdmin2026\",\"confirm_password\":\"NewAdmin2026\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.message").value("Password updated successfully"));

        // Reused token is rejected
        assertFalse(resetService.isTokenValid(secondToken));
        MvcResult reusePage = mockMvc.perform(get("/login")).andReturn();
        MockHttpSession reuseSession = (MockHttpSession) reusePage.getRequest().getSession(false);
        String reuseCsrf = (String) reuseSession.getAttribute(AdminPasswordResetController.SESSION_ADMIN_CSRF_TOKEN);
        mockMvc.perform(post("/reset-password")
                        .session(reuseSession)
                        .header("X-CSRF-Token", reuseCsrf)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + secondToken + "\",\"new_password\":\"Another999\",\"confirm_password\":\"Another999\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.invalid_token").value(true));

        // Existing admin session invalidated
        assertNull(adminAuthService.requireActiveAdmin(existingAdminSession));

        // Expired token is rejected
        mailSvc.requestReset(admin.getEmail(), "10.10.0.1");
        String thirdToken = extractTokenFromEmail(sentEmails.get(2));
        jdbcTemplate.update(
                "UPDATE admin_password_reset_tokens SET expires_at = DATE_SUB(NOW(), INTERVAL 1 MINUTE) WHERE token_hash = ?",
                AdminPasswordResetService.sha256Hex(thirdToken));
        assertFalse(resetService.isTokenValid(thirdToken));
        mockMvc.perform(get("/reset-password").param("token", thirdToken))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("This reset link is invalid or has expired")));

        // Sign in with new password succeeds
        mockMvc.perform(post("/login")
                        .param("username", admin.getEmail())
                        .param("password", "NewAdmin2026")
                        .param("login_role_hint", "admin"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/admin/dashboard"));

        assertNotNull(userDao.findById(admin.getUserId()));
    }

    @Test
    void adminProfileEmailChangeRequiresPasswordAndConfirmationLink() throws Exception {
        AdminAccount admin = createApprovedAdmin("Profile Email Admin", "oldadmin@pesitm.edu");

        MvcResult loginRes = mockMvc.perform(post("/login")
                        .param("username", admin.getEmail())
                        .param("password", "OldAdmin123")
                        .param("login_role_hint", "admin"))
                .andExpect(status().is3xxRedirection())
                .andReturn();
        MockHttpSession adminSession = (MockHttpSession) loginRes.getRequest().getSession(false);
        String csrf = AdminPasswordResetController.ensureAdminCsrfToken(adminSession);

        // Wrong current password rejected
        mockMvc.perform(post("/admin/profile/email-change")
                        .session(adminSession)
                        .header("X-CSRF-Token", csrf)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"current_password\":\"WrongPass1\",\"new_email\":\"verifiednew@pesitm.edu\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false));

        // Correct current password creates pending email-change token without changing email yet
        mockMvc.perform(post("/admin/profile/email-change")
                        .session(adminSession)
                        .header("X-CSRF-Token", csrf)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"current_password\":\"OldAdmin123\",\"new_email\":\"verifiednew@pesitm.edu\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        assertEquals("oldadmin@pesitm.edu", adminAccountDao.findById(admin.getAdminId()).getEmail());

        // Confirm via service token flow
        List<MimeMessage> sent = new ArrayList<>();
        AdminPasswordResetService svc = createSyncMailCapturingService(sent);
        svc.requestEmailChange(adminAccountDao.findById(admin.getAdminId()), "OldAdmin123", "verifiednew@pesitm.edu");
        assertEquals(1, sent.size());
        String verifyToken = extractTokenFromEmail(sent.get(0));

        mockMvc.perform(get("/admin/verify-email").param("token", verifyToken).session(adminSession))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("verifiednew@pesitm.edu")));

        assertEquals("verifiednew@pesitm.edu", adminAccountDao.findById(admin.getAdminId()).getEmail());
        assertEquals("verifiednew@pesitm.edu", userDao.findById(admin.getUserId()).getEmail());
    }

    @Test
    void rateLimitsAfterFiveRequestsPerHour() throws Exception {
        MockHttpSession session = sessionWithCsrf();
        String csrf = (String) session.getAttribute(AdminPasswordResetController.SESSION_ADMIN_CSRF_TOKEN);

        for (int i = 0; i < 5; i++) {
            mockMvc.perform(post("/admin/forgot-password")
                            .session(session)
                            .header("X-CSRF-Token", csrf)
                            .header("X-Forwarded-For", "198.51.100.77")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"identifier\":\"ratelimit" + i + "@pesitm.edu\"}"))
                    .andExpect(status().isOk());
        }

        mockMvc.perform(post("/admin/forgot-password")
                        .session(session)
                        .header("X-CSRF-Token", csrf)
                        .header("X-Forwarded-For", "198.51.100.77")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"identifier\":\"ratelimit5@pesitm.edu\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    void malformedJsonStillReturnsJsonErrorResponse() throws Exception {
        MockHttpSession session = sessionWithCsrf();
        String csrf = (String) session.getAttribute(AdminPasswordResetController.SESSION_ADMIN_CSRF_TOKEN);

        mockMvc.perform(post("/admin/forgot-password")
                        .session(session)
                        .header("X-CSRF-Token", csrf)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{invalid-json"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.success").value(false));
    }
}
