package edu.pesit.bustracker;

import edu.pesit.bustracker.controller.AuthController;
import edu.pesit.bustracker.dao.CollegeStudentDao;
import edu.pesit.bustracker.dao.PasswordResetDao;
import edu.pesit.bustracker.dao.UserDao;
import edu.pesit.bustracker.model.OfficialCollegeStudent;
import edu.pesit.bustracker.service.CollegeStudentService;
import edu.pesit.bustracker.service.PasswordResetService;
import edu.pesit.bustracker.service.PasswordService;
import edu.pesit.bustracker.service.Msg91Verifier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class StudentPasswordResetTests {

    @Autowired private PasswordResetDao passwordResetDao;
    @Autowired private UserDao userDao;
    @Autowired private PasswordService passwordService;
    @Autowired private CollegeStudentDao collegeStudentDao;
    @Autowired private CollegeStudentService collegeStudentService;
    @Autowired private AuthController authController;
    @Autowired private JdbcTemplate jdbcTemplate;

    private PasswordResetService createService() {
        // Stands in for MSG91: accepts only the token "good-<phone>"
        Msg91Verifier fake = new Msg91Verifier() {
            @Override public boolean isConfigured() { return true; }
            @Override public boolean verifiedFor(String token, String phone10) {
                return token.startsWith("good-" + phone10);
            }
        };
        return new PasswordResetService(passwordResetDao, userDao, passwordService, fake);
    }

    @Test
    void expiredAndForeignTokensAreRejected() {
        userDao.registerStudent("rst_stu1", "rst_stu1@pesitm.edu",
                passwordService.hashPassword("oldpass1"), "Reset Student One",
                "4PM24CS901", "CSE", "9111222331");
        PasswordResetService svc = createService();

        assertEquals(404, svc.sendResetOtp("9999999990", null, "10.0.0.10").get("status"));
        assertEquals("919111222331", svc.sendResetOtp("9111222331", null, "10.0.0.11").get("identifier"));
        assertEquals(Boolean.FALSE, svc.verifyResetOtp("9111222331", "good-9000000000").get("success"));

        jdbcTemplate.update("UPDATE student_password_reset_otps SET expires_at = DATE_SUB(NOW(), INTERVAL 5 SECOND) WHERE phone10 = '9111222331'");
        assertEquals(Boolean.TRUE, svc.verifyResetOtp("9111222331", "good-9111222331").get("expired"));
    }

    @Test
    void verifiedTokenResetsPasswordOnce() {
        userDao.registerStudent("rst_stu2", "rst_stu2@pesitm.edu",
                passwordService.hashPassword("initial99"), "Reset Student Two",
                "4PM24CS902", "CSE", "9111222332");
        PasswordResetService svc = createService();

        svc.sendResetOtp("9111222332", null, "10.0.0.20");
        String token = (String) svc.verifyResetOtp("9111222332", "good-9111222332").get("reset_token");
        assertNotNull(token);
        assertEquals(Boolean.TRUE, svc.completePasswordReset(token, "freshPass123", "freshPass123").get("success"));
        assertEquals(Boolean.FALSE, svc.completePasswordReset(token, "other999", "other999").get("success"));

        assertEquals("redirect:/student/dashboard", authController.handleLogin(
                "rst_stu2", "freshPass123", "student", new MockHttpSession(), new RedirectAttributesModelMap()));
    }

    @Test
    void sharedPhoneRequiresUsnAndRegistrationDoesNotLeakOtpPreview() {
        userDao.registerStudent("sh_stu1", "sh1@pesitm.edu",
                passwordService.hashPassword("pass111"), "Shared Phone A",
                "4PM24CS911", "CSE", "9111222333");
        userDao.registerStudent("sh_stu2", "sh2@pesitm.edu",
                passwordService.hashPassword("pass222"), "Shared Phone B",
                "4PM24CS912", "CSE", "9111222333");

        PasswordResetService svc = createService();

        Map<String, Object> needUsn = svc.sendResetOtp("9111222333", null, "10.0.0.30");
        assertEquals(Boolean.FALSE, needUsn.get("success"));
        assertEquals(Boolean.TRUE, needUsn.get("requires_usn"));

        Map<String, Object> withUsn = svc.sendResetOtp("9111222333", "4PM24CS912", "10.0.0.30");
        assertEquals(Boolean.TRUE, withUsn.get("success"));

        // Registration OTP API must NOT return otp_preview or include OTP inside message
        OfficialCollegeStudent official = collegeStudentDao.createOfficialStudent(
                "No Leak Student", "4PM24CS919", "LIB-NL-919", "CSE", "2nd Year",
                "noleak919@pesitm.edu", "9111222339", "Alkola", null);
        assertNotNull(official);
        Map<String, Object> regOtp = collegeStudentService.requestVerificationOtp(
                "4PM24CS919", "No Leak Student", "CSE", "2nd Year", "noleak919@pesitm.edu", "9111222339");
        assertEquals(Boolean.TRUE, regOtp.get("success"));
        assertFalse(regOtp.containsKey("otp_preview"));
        assertFalse(String.valueOf(regOtp.get("message")).matches(".*\\b\\d{6}\\b.*"));
    }
}
