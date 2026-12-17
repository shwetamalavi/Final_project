package edu.pesit.bustracker.controller;

import edu.pesit.bustracker.dao.DriverDao;
import edu.pesit.bustracker.dao.ParentDao;
import edu.pesit.bustracker.dao.UserDao;
import edu.pesit.bustracker.model.AdminAccount;
import edu.pesit.bustracker.model.Driver;
import edu.pesit.bustracker.model.Parent;
import edu.pesit.bustracker.model.User;
import edu.pesit.bustracker.service.AdminAuthService;
import edu.pesit.bustracker.service.CollegeStudentService;
import edu.pesit.bustracker.service.PasswordResetService;
import edu.pesit.bustracker.service.PasswordService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.LinkedHashMap;
import java.util.Map;

@Controller
public class AuthController {

    private static final String SESSION_DRIVER_VERIFIED_ID = "DRIVER_VERIFIED_ID";
    private static final String SESSION_DRIVER_VERIFIED_PHONE = "DRIVER_VERIFIED_PHONE";

    private final UserDao userDao;
    private final DriverDao driverDao;
    private final ParentDao parentDao;
    private final PasswordService passwordService;
    private final CollegeStudentService collegeStudentService;
    private final AdminAuthService adminAuthService;
    private final PasswordResetService passwordResetService;

    public AuthController(UserDao userDao, DriverDao driverDao, ParentDao parentDao,
                          PasswordService passwordService, CollegeStudentService collegeStudentService,
                          AdminAuthService adminAuthService, PasswordResetService passwordResetService) {
        this.userDao = userDao;
        this.driverDao = driverDao;
        this.parentDao = parentDao;
        this.passwordService = passwordService;
        this.collegeStudentService = collegeStudentService;
        this.adminAuthService = adminAuthService;
        this.passwordResetService = passwordResetService;
    }

    @GetMapping("/")
    public String index(HttpSession session) {
        return "index";
    }

    @GetMapping("/login")
    public String showLogin(HttpSession session, Model model) {
        model.addAttribute("admin_csrf_token", AdminPasswordResetController.ensureAdminCsrfToken(session));
        return "login";
    }

    @GetMapping("/school-pu/login")
    public String showSchoolPuLogin() {
        return "school_pu_login";
    }

    @PostMapping("/school-pu/login")
    public String handleSchoolPuLogin(@RequestParam("username") String username,
                                      @RequestParam("password") String password,
                                      @RequestParam(value = "login_role_hint", required = false) String loginRoleHint,
                                      HttpSession session,
                                      RedirectAttributes redirectAttributes) {
        return authenticatePortalLogin(username, password, loginRoleHint, true, session, redirectAttributes);
    }

    @PostMapping("/login")
    public String handleLogin(@RequestParam("username") String username,
                              @RequestParam("password") String password,
                              @RequestParam(value = "login_role_hint", required = false) String loginRoleHint,
                              HttpSession session,
                              RedirectAttributes redirectAttributes) {
        return authenticatePortalLogin(username, password, loginRoleHint, false, session, redirectAttributes);
    }

    private String authenticatePortalLogin(String username,
                                           String password,
                                           String loginRoleHint,
                                           boolean isSchoolPuPortal,
                                           HttpSession session,
                                           RedirectAttributes redirectAttributes) {

        username = username != null ? username.trim() : "";
        password = password != null ? password.trim() : "";
        boolean isAdminAttempt = "admin".equalsIgnoreCase(loginRoleHint);
        String loginBase = isSchoolPuPortal ? "/school-pu/login" : "/login";

        if (username.isEmpty() || password.isEmpty()) {
            redirectAttributes.addFlashAttribute("error", isAdminAttempt
                    ? "Please enter both registered email ID and password."
                    : "Please enter both username and password.");
            return isAdminAttempt ? "redirect:" + loginBase + "?role=admin" : "redirect:" + loginBase;
        }

        // First check Admins / Super Admin authorization table (`admins`)
        Map<String, Object> adminAuth = adminAuthService.authenticateAdmin(username, password);
        if (Boolean.TRUE.equals(adminAuth.get("matched_admin"))) {
            if (!Boolean.TRUE.equals(adminAuth.get("success"))) {
                redirectAttributes.addFlashAttribute("error", String.valueOf(adminAuth.get("error")));
                return "redirect:" + loginBase + "?role=admin";
            }
            AdminAccount admin = (AdminAccount) adminAuth.get("admin");
            String sessionRole = "SUPER_ADMIN".equalsIgnoreCase(admin.getRole()) ? "super_admin" : "admin";
            session.setAttribute("user_id", admin.getUserId());
            session.setAttribute("admin_id", admin.getAdminId());
            session.setAttribute("username", admin.getUsername() != null ? admin.getUsername() : admin.getEmail());
            session.setAttribute("full_name", admin.getName());
            session.setAttribute("email", admin.getEmail());
            session.setAttribute("role", sessionRole);
            session.setAttribute("admin_role", admin.getRole());
            session.setAttribute("admin_session_version", admin.getSessionVersion() != null ? admin.getSessionVersion() : 1);

            redirectAttributes.addFlashAttribute("success",
                    "SUPER_ADMIN".equalsIgnoreCase(admin.getRole())
                            ? "Welcome back, Super Admin (" + admin.getName() + ")!"
                            : "Welcome back, " + admin.getName() + "!");
            return isSchoolPuPortal ? "redirect:/school-pu/admin/dashboard" : "redirect:/admin/dashboard";
        }

        // On Admin login tab, ONLY accounts in `admins` (APPROVED & active) may sign in via registered email ID
        if (isAdminAttempt) {
            redirectAttributes.addFlashAttribute("error", "No approved Admin account matches this email ID. Please register or verify your email.");
            return "redirect:" + loginBase + "?role=admin";
        }

        java.util.List<User> candidates = userDao.findLoginCandidates(username);
        User user = null;
        for (User candidate : candidates) {
            if (Boolean.TRUE.equals(candidate.getIsActive())
                    && passwordService.matches(password, candidate.getPasswordHash())) {
                user = candidate;
                break;
            }
        }

        if (user == null) {
            redirectAttributes.addFlashAttribute("error", "Invalid username or password. Please try again.");
            return "redirect:" + loginBase;
        }

        // Block unverified/orphan users claiming admin/super_admin role without an approved record in `admins`
        if ("admin".equalsIgnoreCase(user.getRole()) || "super_admin".equalsIgnoreCase(user.getRole())) {
            redirectAttributes.addFlashAttribute("error", AdminAuthService.MSG_PENDING);
            return "redirect:" + loginBase + "?role=admin";
        }

        if (isSchoolPuPortal && "student".equalsIgnoreCase(user.getRole())) {
            redirectAttributes.addFlashAttribute("error", "Please use the Parent, Driver, or Admin account for School & PU Sign In.");
            return "redirect:" + loginBase + "?role=parent";
        }

        // Store in session
        session.setAttribute("user_id", user.getId());
        session.setAttribute("username", user.getUsername());
        session.setAttribute("full_name", user.getFullName());
        session.setAttribute("role", user.getRole());

        // Cache driver id if driver
        if ("driver".equalsIgnoreCase(user.getRole())) {
            Driver driver = driverDao.findByUserId(user.getId());
            if (driver != null) {
                session.setAttribute("driver_id", driver.getId());
            } else {
                redirectAttributes.addFlashAttribute("error", "Driver profile not found. Please contact Admin.");
                session.invalidate();
                return "redirect:" + loginBase;
            }
        }

        // Cache parent id if parent (must be approved by school admin)
        if ("parent".equalsIgnoreCase(user.getRole())) {
            Parent parent = parentDao.findByUserId(user.getId());
            if (parent == null) {
                redirectAttributes.addFlashAttribute("error", "Parent profile not found. Please contact School Admin.");
                session.invalidate();
                return "redirect:" + loginBase + "?role=parent";
            }
            if (!"APPROVED".equalsIgnoreCase(parent.getApprovalStatus())) {
                String msg = "PENDING".equalsIgnoreCase(parent.getApprovalStatus())
                        ? "Your parent account is awaiting School Administrator approval."
                        : "Your parent account has been suspended by the School Administrator.";
                redirectAttributes.addFlashAttribute("error", msg);
                session.invalidate();
                return "redirect:" + loginBase + "?role=parent";
            }
            session.setAttribute("parent_id", parent.getId());
        }

        redirectAttributes.addFlashAttribute("success", "Welcome back, " + user.getFullName() + "!");

        return switch (user.getRole().toLowerCase()) {
            case "admin" -> isSchoolPuPortal ? "redirect:/school-pu/admin/dashboard" : "redirect:/admin/dashboard";
            case "driver" -> isSchoolPuPortal ? "redirect:/school-pu/driver/dashboard" : "redirect:/driver/dashboard";
            case "parent" -> "redirect:/school-pu/parent/dashboard";
            default -> "redirect:/student/dashboard";
        };
    }

    @PostMapping("/login/driver/verify-mobile")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> verifyDriverMobile(@RequestBody Map<String, Object> payload,
                                                                  HttpSession session) {
        String fullName = str(payload.get("full_name"));
        String countryCode = str(payload.get("country_code"));
        if (countryCode.isEmpty()) countryCode = "+91";
        String rawPhone = str(payload.get("phone"));
        String phone10 = DriverDao.normalizeIndianPhoneLast10(rawPhone);

        if (fullName.isEmpty() || phone10.length() != 10) {
            session.removeAttribute(SESSION_DRIVER_VERIFIED_ID);
            session.removeAttribute(SESSION_DRIVER_VERIFIED_PHONE);
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false,
                    "error", "Please enter your full name and a valid 10-digit mobile number (+91)."
            ));
        }

        Driver driver = driverDao.findActiveDriverByNameAndPhone(fullName, phone10);
        if (driver == null) {
            session.removeAttribute(SESSION_DRIVER_VERIFIED_ID);
            session.removeAttribute(SESSION_DRIVER_VERIFIED_PHONE);
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false,
                    "error", "Verification failed. Driver name or " + countryCode + " mobile number does not match Admin database records."
            ));
        }

        session.setAttribute(SESSION_DRIVER_VERIFIED_ID, driver.getId());
        session.setAttribute(SESSION_DRIVER_VERIFIED_PHONE, phone10);

        return ResponseEntity.ok(Map.of(
                "success", true,
                "driver_id", driver.getId(),
                "full_name", driver.getFullName(),
                "verified_phone", countryCode + " " + phone10,
                "message", "Verified against Admin records for " + driver.getFullName() + " (" + countryCode + " " + phone10 + "). You can sign in now."
        ));
    }

    @PostMapping("/school-pu/login/driver")
    public String handleSchoolPuDriverLogin(@RequestParam("full_name") String fullName,
                                            @RequestParam(value = "country_code", defaultValue = "+91") String countryCode,
                                            @RequestParam("phone") String phone,
                                            HttpSession session,
                                            RedirectAttributes redirectAttributes) {
        return authenticateDriverMobileLogin(fullName, phone, true, session, redirectAttributes);
    }

    @PostMapping("/login/driver")
    public String handleDriverLogin(@RequestParam("full_name") String fullName,
                                    @RequestParam(value = "country_code", defaultValue = "+91") String countryCode,
                                    @RequestParam("phone") String phone,
                                    HttpSession session,
                                    RedirectAttributes redirectAttributes) {
        return authenticateDriverMobileLogin(fullName, phone, false, session, redirectAttributes);
    }

    private String authenticateDriverMobileLogin(String fullName,
                                                 String phone,
                                                 boolean isSchoolPuPortal,
                                                 HttpSession session,
                                                 RedirectAttributes redirectAttributes) {
        String cleanName = str(fullName);
        String phone10 = DriverDao.normalizeIndianPhoneLast10(phone);
        String loginBase = isSchoolPuPortal ? "/school-pu/login" : "/login";

        redirectAttributes.addFlashAttribute("drv_full_name", cleanName);
        redirectAttributes.addFlashAttribute("drv_phone", phone10.isEmpty() ? str(phone) : phone10);

        if (cleanName.isEmpty() || phone10.length() != 10) {
            redirectAttributes.addFlashAttribute("error", "Please enter your name and valid +91 mobile number.");
            return "redirect:" + loginBase + "?role=driver";
        }

        Driver driver = driverDao.findActiveDriverByNameAndPhone(cleanName, phone10);
        if (driver == null) {
            session.removeAttribute(SESSION_DRIVER_VERIFIED_ID);
            session.removeAttribute(SESSION_DRIVER_VERIFIED_PHONE);
            redirectAttributes.addFlashAttribute("error", "Verification failed. Driver name or +91 mobile number does not match Admin database records.");
            return "redirect:" + loginBase + "?role=driver";
        }

        session.removeAttribute(SESSION_DRIVER_VERIFIED_ID);
        session.removeAttribute(SESSION_DRIVER_VERIFIED_PHONE);

        User user = userDao.findById(driver.getUserId());
        if (user == null || !user.getIsActive()) {
            redirectAttributes.addFlashAttribute("error", "Driver account is inactive. Please contact Admin.");
            return "redirect:" + loginBase + "?role=driver";
        }

        session.setAttribute("user_id", user.getId());
        session.setAttribute("username", user.getUsername());
        session.setAttribute("full_name", driver.getFullName());
        session.setAttribute("role", "driver");
        session.setAttribute("driver_id", driver.getId());

        redirectAttributes.addFlashAttribute("success", "Welcome back, " + driver.getFullName() + "!");
        return isSchoolPuPortal ? "redirect:/school-pu/driver/dashboard" : "redirect:/driver/dashboard";
    }

    @GetMapping("/register")
    public String showRegister() {
        return "register";
    }

    @GetMapping("/admin/register")
    public String showAdminRegister() {
        return "admin_register";
    }

    @PostMapping("/admin/register")
    public String handleAdminRegister(@RequestParam("name") String name,
                                      @RequestParam("email") String email,
                                      @RequestParam("phone") String phone,
                                      @RequestParam("department") String department,
                                      @RequestParam("password") String password,
                                      @RequestParam("confirm_password") String confirmPassword,
                                      RedirectAttributes redirectAttributes) {
        Map<String, Object> result = adminAuthService.registerAdmin(name, email, phone, department, password, confirmPassword);
        if (!Boolean.TRUE.equals(result.get("success"))) {
            redirectAttributes.addFlashAttribute("error", String.valueOf(result.get("error")));
            redirectAttributes.addFlashAttribute("adm_name", name);
            redirectAttributes.addFlashAttribute("adm_email", email);
            redirectAttributes.addFlashAttribute("adm_phone", phone);
            redirectAttributes.addFlashAttribute("adm_dept", department);
            return "redirect:/admin/register";
        }
        redirectAttributes.addFlashAttribute("success", String.valueOf(result.get("message")));
        return "redirect:/login?role=admin";
    }

    @GetMapping("/register/lookup")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> lookupStudentByBarcode(
            @RequestParam(value = "code", required = false) String code) {
        Map<String, Object> res = collegeStudentService.lookupOfficialStudentByCode(code);
        return ResponseEntity.ok(res);
    }

    @PostMapping("/register/request-otp")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> requestRegistrationOtp(@RequestBody Map<String, Object> payload) {
        String identifier = str(payload.get("usn_or_student_id"));
        if (identifier.isEmpty()) identifier = str(payload.get("roll_number"));
        String fullName = str(payload.get("full_name"));
        String department = str(payload.get("department"));
        String yearOfStudy = str(payload.get("year_of_study"));
        String email = str(payload.get("email"));
        String phone = str(payload.get("phone"));

        Map<String, Object> res = collegeStudentService.requestVerificationOtp(
                identifier, fullName, department, yearOfStudy, email, phone);
        return Boolean.TRUE.equals(res.get("success"))
                ? ResponseEntity.ok(res)
                : ResponseEntity.badRequest().body(res);
    }

    @PostMapping("/register")
    public String handleRegister(@RequestParam(value = "username", required = false) String username,
                                 @RequestParam("full_name") String fullName,
                                 @RequestParam("email") String email,
                                 @RequestParam(value = "usn_or_student_id", required = false) String usnOrStudentId,
                                 @RequestParam(value = "roll_number", required = false) String rollNumber,
                                 @RequestParam("department") String department,
                                 @RequestParam("year_of_study") String yearOfStudy,
                                 @RequestParam("phone") String phone,
                                 @RequestParam(value = "verification_code", required = false) String verificationCode,
                                 @RequestParam("password") String password,
                                 @RequestParam("confirm_password") String confirmPassword,
                                 RedirectAttributes redirectAttributes) {

        String rawId = (usnOrStudentId != null && !usnOrStudentId.isBlank()) ? usnOrStudentId : rollNumber;
        String identifier = CollegeStudentService.cleanScannedCode(rawId);
        try {
            Map<String, Object> result = collegeStudentService.registerVerifiedStudent(
                    identifier, fullName, department, yearOfStudy, email, phone,
                    username, verificationCode, password, confirmPassword);

            if (!Boolean.TRUE.equals(result.get("success"))) {
                redirectAttributes.addFlashAttribute("error", String.valueOf(result.get("error")));
                redirectAttributes.addFlashAttribute("reg_full_name", fullName);
                redirectAttributes.addFlashAttribute("reg_identifier", identifier);
                redirectAttributes.addFlashAttribute("reg_department", department);
                redirectAttributes.addFlashAttribute("reg_year", yearOfStudy);
                redirectAttributes.addFlashAttribute("reg_email", email);
                redirectAttributes.addFlashAttribute("reg_phone", phone);
                redirectAttributes.addFlashAttribute("reg_username", username);
                return "redirect:/register";
            }

            String createdUsername = String.valueOf(result.get("username"));
            redirectAttributes.addFlashAttribute("registered_identifier", createdUsername);
            redirectAttributes.addFlashAttribute("success",
                    "Student Registration complete! Sign in with your Library Number ('" + createdUsername + "'), Full Name, or Official Email.");
            return "redirect:/login";
        } catch (Exception e) {
            redirectAttributes.addFlashAttribute("error", "Registration failed: " + e.getMessage());
            return "redirect:/register";
        }
    }

    // =========================================================================
    // STUDENT MOBILE OTP PASSWORD RESET
    // =========================================================================

    private static String extractClientIp(HttpServletRequest request) {
        if (request == null) return "unknown";
        String cfIp = request.getHeader("CF-Connecting-IP");
        if (cfIp != null && !cfIp.isBlank()) return cfIp.trim();
        String xff = request.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            int comma = xff.indexOf(',');
            return (comma > 0 ? xff.substring(0, comma) : xff).trim();
        }
        return request.getRemoteAddr() != null ? request.getRemoteAddr() : "unknown";
    }

    private static ResponseEntity<Map<String, Object>> toJsonResponse(Map<String, Object> serviceResult) {
        Map<String, Object> body = new LinkedHashMap<>(serviceResult);
        int status = body.remove("status") instanceof Number n ? n.intValue() : 200;
        return ResponseEntity.status(status).body(body);
    }

    @PostMapping("/forgot-password/send-otp")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> sendForgotPasswordOtp(
            @RequestBody Map<String, Object> payload,
            HttpServletRequest request) {
        String phone = str(payload.get("phone"));
        String usn = str(payload.get("usn"));
        String ip = extractClientIp(request);
        return toJsonResponse(passwordResetService.sendResetOtp(phone, usn, ip));
    }

    @PostMapping("/forgot-password/verify-otp")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> verifyForgotPasswordOtp(
            @RequestBody Map<String, Object> payload) {
        String phone = str(payload.get("phone"));
        String accessToken = str(payload.get("access_token"));
        return toJsonResponse(passwordResetService.verifyResetOtp(phone, accessToken));
    }

    @PostMapping("/forgot-password/reset")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> resetPasswordWithToken(
            @RequestBody Map<String, Object> payload) {
        String token = str(payload.get("reset_token"));
        Object rawNew = payload.get("new_password");
        Object rawConfirm = payload.get("confirm_password");
        return toJsonResponse(passwordResetService.completePasswordReset(
                token,
                rawNew != null ? rawNew.toString() : "",
                rawConfirm != null ? rawConfirm.toString() : ""
        ));
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    @GetMapping("/logout")
    public String logout(HttpSession session, RedirectAttributes redirectAttributes) {
        session.invalidate();
        redirectAttributes.addFlashAttribute("info", "You have been logged out successfully.");
        return "redirect:/";
    }
}
