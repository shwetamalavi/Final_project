package edu.pesit.bustracker.controller;

import edu.pesit.bustracker.dao.BusDao;
import edu.pesit.bustracker.dao.CollegeStudentDao;
import edu.pesit.bustracker.dao.RouteDao;
import edu.pesit.bustracker.dao.UserDao;
import edu.pesit.bustracker.model.Bus;
import edu.pesit.bustracker.model.FeePayment;
import edu.pesit.bustracker.model.Route;
import edu.pesit.bustracker.model.Student;
import edu.pesit.bustracker.model.StudentRegistration;
import edu.pesit.bustracker.model.User;
import edu.pesit.bustracker.service.AdminAuthService;
import edu.pesit.bustracker.service.CollegeStudentService;
import edu.pesit.bustracker.service.FeePaymentService;
import edu.pesit.bustracker.service.GoogleMapsService;
import edu.pesit.bustracker.service.PasswordResetService;
import edu.pesit.bustracker.service.PasswordService;
import jakarta.servlet.http.HttpSession;
import org.springframework.core.io.Resource;
import org.springframework.core.io.UrlResource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

@Controller
@RequestMapping("/student")
public class StudentController {

    private static final Pattern EMAIL_PATTERN = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    private final BusDao busDao;
    private final RouteDao routeDao;
    private final UserDao userDao;
    private final CollegeStudentDao collegeStudentDao;
    private final CollegeStudentService collegeStudentService;
    private final FeePaymentService feePaymentService;
    private final AdminAuthService adminAuthService;
    private final GoogleMapsService googleMapsService;
    private final PasswordService passwordService;

    public StudentController(BusDao busDao, RouteDao routeDao,
                             UserDao userDao,
                             CollegeStudentDao collegeStudentDao,
                             CollegeStudentService collegeStudentService,
                             FeePaymentService feePaymentService,
                             AdminAuthService adminAuthService,
                             GoogleMapsService googleMapsService,
                             PasswordService passwordService) {
        this.busDao = busDao;
        this.routeDao = routeDao;
        this.userDao = userDao;
        this.collegeStudentDao = collegeStudentDao;
        this.collegeStudentService = collegeStudentService;
        this.feePaymentService = feePaymentService;
        this.adminAuthService = adminAuthService;
        this.googleMapsService = googleMapsService;
        this.passwordService = passwordService;
    }

    private boolean hasStudentOrActiveAdminAccess(HttpSession session) {
        String role = (String) session.getAttribute("role");
        if ("student".equalsIgnoreCase(role)) return true;
        return adminAuthService.requireActiveAdmin(session) != null;
    }

    @GetMapping("/dashboard")
    public String dashboard(HttpSession session, Model model, RedirectAttributes redirectAttributes) {
        String role = (String) session.getAttribute("role");
        if (role == null) {
            session.setAttribute("role", "student");
            session.setAttribute("username", "student1");
            session.setAttribute("full_name", "Student / Commuter");
            role = "student";
        }

        if (!hasStudentOrActiveAdminAccess(session)) {
            redirectAttributes.addFlashAttribute("error", "Access Denied: You do not have permission to view this page.");
            return "redirect:/";
        }

        Integer userId = (Integer) session.getAttribute("user_id");
        StudentRegistration studentRegistration = (userId != null) ? collegeStudentDao.findRegistrationByUserId(userId) : null;
        List<FeePayment> feePayments = (userId != null) ? feePaymentService.getPaymentsForStudent(userId) : List.of();
        Map<String, Object> studentProfile = buildStudentProfile(userId, session, studentRegistration, feePayments);

        List<Bus> buses = busDao.findAllBuses(null).stream()
                .filter(b -> b.getCategory() == null || "college".equalsIgnoreCase(b.getCategory()))
                .filter(b -> b.getBusName() == null || (!b.getBusName().toLowerCase().contains("school") && !b.getBusName().toLowerCase().contains("pu ")))
                .toList();

        List<Route> routes = routeDao.findAllRoutes().stream()
                .filter(r -> r.getCategory() == null || "college".equalsIgnoreCase(r.getCategory()))
                .filter(r -> r.getRouteName() == null || (!r.getRouteName().toLowerCase().contains("school") && !r.getRouteName().toLowerCase().contains("pu ")))
                .toList();

        model.addAttribute("buses", buses);
        model.addAttribute("routes", routes);
        model.addAttribute("student_registration", studentRegistration);
        model.addAttribute("student_profile", studentProfile);
        model.addAttribute("fee_payments", feePayments);
        model.addAttribute("student_name", session.getAttribute("full_name"));
        model.addAttribute("google_maps_api_key", googleMapsService.getApiKey());
        model.addAttribute("google_maps_configured", googleMapsService.isGoogleApiConfigured());
        model.addAttribute("app_title", "TRANSITX-Real-Time bus Tracking and ETA System");
        model.addAttribute("college_name", "PES Institute of Technology (PESIT)");

        return "student_dashboard";
    }

    @PostMapping("/pay-fees")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> submitFeePayment(
            @RequestParam("student_name") String studentName,
            @RequestParam("student_email") String studentEmail,
            @RequestParam("usn") String usn,
            @RequestParam("department") String department,
            @RequestParam("study_year") String studyYear,
            @RequestParam("section") String section,
            @RequestParam("semester") String semester,
            @RequestParam(value = "contact_phone", required = false) String contactPhone,
            @RequestParam(value = "utr_number", required = false) String utrNumber,
            @RequestParam("receipt_file") MultipartFile receiptFile,
            HttpSession session) {
        if (!hasStudentOrActiveAdminAccess(session)) {
            return ResponseEntity.status(403).body(Map.of("success", false, "error", "Unauthorized access."));
        }
        Integer userId = (Integer) session.getAttribute("user_id");
        try {
            Map<String, Object> result = feePaymentService.submitFeePayment(
                    userId, studentName, studentEmail, usn, department, studyYear, section, semester,
                    contactPhone, utrNumber, receiptFile);
            return Boolean.TRUE.equals(result.get("success"))
                    ? ResponseEntity.ok(result)
                    : ResponseEntity.badRequest().body(result);
        } catch (Exception e) {
            return ResponseEntity.internalServerError().body(Map.of(
                    "success", false,
                    "error", "Failed to process fee payment submission: " + e.getMessage()
            ));
        }
    }

    @GetMapping("/fee-payments")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> listMyFeePayments(HttpSession session) {
        if (!hasStudentOrActiveAdminAccess(session)) {
            return ResponseEntity.status(403).body(Map.of("success", false, "error", "Unauthorized access."));
        }
        Integer userId = (Integer) session.getAttribute("user_id");
        List<FeePayment> payments = feePaymentService.getPaymentsForStudent(userId);
        return ResponseEntity.ok(Map.of("success", true, "payments", payments));
    }

    @GetMapping("/fee-receipts/{filename:.+}")
    public ResponseEntity<Resource> viewFeeReceipt(@PathVariable("filename") String filename, HttpSession session) {
        String role = (String) session.getAttribute("role");
        if (role == null) {
            return ResponseEntity.status(403).build();
        }
        try {
            Path p = feePaymentService.resolveStoredReceipt(filename);
            if (p == null) return ResponseEntity.notFound().build();
            Resource resource = new UrlResource(p.toUri());
            String contentType = Files.probeContentType(p);
            MediaType mediaType = (contentType != null) ? MediaType.parseMediaType(contentType) : MediaType.APPLICATION_OCTET_STREAM;
            return ResponseEntity.ok().contentType(mediaType).body(resource);
        } catch (Exception e) {
            return ResponseEntity.internalServerError().build();
        }
    }

    @PostMapping("/submit-usn")
    public String submitUsnLater(@RequestParam("usn") String usn,
                                 HttpSession session,
                                 RedirectAttributes redirectAttributes) {
        Integer userId = (Integer) session.getAttribute("user_id");
        String role = (String) session.getAttribute("role");
        if (userId == null || (!"student".equalsIgnoreCase(role) && !"admin".equalsIgnoreCase(role))) {
            redirectAttributes.addFlashAttribute("error", "Please sign in with your Student account to submit your USN.");
            return "redirect:/login";
        }

        Map<String, Object> result = collegeStudentService.submitStudentUsnLater(userId, usn);
        if (Boolean.TRUE.equals(result.get("success"))) {
            redirectAttributes.addFlashAttribute("success", String.valueOf(result.get("message")));
        } else {
            redirectAttributes.addFlashAttribute("error", String.valueOf(result.get("error")));
        }
        return "redirect:/student/dashboard";
    }

    @PostMapping("/profile/contact")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> updateContactDetails(
            @RequestBody Map<String, Object> payload,
            HttpSession session) {
        if (!hasStudentOrActiveAdminAccess(session)) {
            return ResponseEntity.status(403).body(Map.of("success", false, "error", "Unauthorized access."));
        }
        Integer userId = (Integer) session.getAttribute("user_id");
        if (userId == null) {
            return ResponseEntity.status(401).body(Map.of("success", false, "error", "Please sign in with your student account."));
        }

        String rawEmail = payload.get("email") != null ? String.valueOf(payload.get("email")).trim().toLowerCase(Locale.ROOT) : "";
        String rawPhone = payload.get("phone") != null ? String.valueOf(payload.get("phone")).trim() : "";
        String phone10 = PasswordResetService.normalizeIndianPhone10(rawPhone);

        if (rawEmail.isEmpty() || !EMAIL_PATTERN.matcher(rawEmail).matches()) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "error", "Please enter a valid email address."));
        }
        if (phone10.length() != 10) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "error", "Please enter a valid 10-digit mobile number."));
        }
        if (userDao.existsEmailForOtherUser(rawEmail, userId) || userDao.existsOfficialEmailConflictForUser(rawEmail, userId)) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "error", "This email address is already registered to another account."));
        }

        userDao.updateStudentContact(userId, rawEmail, phone10);
        session.setAttribute("email", rawEmail);

        return ResponseEntity.ok(Map.of(
                "success", true,
                "email", rawEmail,
                "phone", phone10,
                "message", "Phone and email updated successfully."
        ));
    }

    @PostMapping("/change-password")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> changePassword(
            @RequestBody Map<String, Object> payload,
            HttpSession session) {
        if (!hasStudentOrActiveAdminAccess(session)) {
            return ResponseEntity.status(403).body(Map.of("success", false, "error", "Unauthorized access."));
        }
        Integer userId = (Integer) session.getAttribute("user_id");
        if (userId == null) {
            return ResponseEntity.status(401).body(Map.of("success", false, "error", "Please sign in to change your password."));
        }

        String currentPassword = payload.get("current_password") != null ? String.valueOf(payload.get("current_password")).trim() : "";
        String newPassword = payload.get("new_password") != null ? String.valueOf(payload.get("new_password")).trim() : "";
        String confirmPassword = payload.get("confirm_password") != null ? String.valueOf(payload.get("confirm_password")).trim() : "";

        if (currentPassword.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "error", "Please enter your current password."));
        }
        if (newPassword.length() < 6) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "error", "New password must be at least 6 characters long."));
        }
        if (!newPassword.equals(confirmPassword)) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "error", "New password and confirm password do not match."));
        }

        User user = userDao.findById(userId);
        if (user == null) {
            return ResponseEntity.status(404).body(Map.of("success", false, "error", "Student account not found."));
        }
        if (!passwordService.matches(currentPassword, user.getPasswordHash())) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "error", "Current password is incorrect."));
        }

        userDao.updatePassword(userId, passwordService.hashPassword(newPassword));
        return ResponseEntity.ok(Map.of("success", true, "message", "Password updated successfully."));
    }

    private Map<String, Object> buildStudentProfile(Integer userId,
                                                    HttpSession session,
                                                    StudentRegistration reg,
                                                    List<FeePayment> feePayments) {
        User user = (userId != null) ? userDao.findById(userId) : null;
        Student student = (userId != null) ? userDao.findStudentByUserId(userId) : null;

        String username = firstNonBlank(
                user != null ? user.getUsername() : null,
                reg != null ? reg.getUsername() : null,
                session != null ? (String) session.getAttribute("username") : null,
                "student"
        );
        String fullName = firstNonBlank(
                reg != null ? reg.getFullName() : null,
                student != null ? student.getFullName() : null,
                user != null ? user.getFullName() : null,
                session != null ? (String) session.getAttribute("full_name") : null,
                username
        );
        String firstName = fullName.trim().split("\\s+")[0];
        String avatarInitial = fullName.trim().isEmpty()
                ? "S"
                : fullName.trim().substring(0, 1).toUpperCase(Locale.ROOT);

        String usnOrRoll = firstNonBlank(
                reg != null ? reg.getUsn() : null,
                reg != null ? reg.getPendingUsn() : null,
                student != null ? student.getRollNumber() : null,
                reg != null ? reg.getStudentIdCode() : null,
                "Not assigned"
        );
        String department = firstNonBlank(
                reg != null ? reg.getDepartment() : null,
                student != null ? student.getDepartment() : null,
                "--"
        );
        String email = firstNonBlank(
                user != null ? user.getEmail() : null,
                reg != null ? reg.getEmail() : null,
                student != null ? student.getEmail() : null,
                "--"
        );
        String phone = firstNonBlank(
                student != null ? student.getPhone() : null,
                reg != null ? reg.getPhone() : null,
                "--"
        );
        String busNumber = firstNonBlank(
                student != null ? student.getAssignedBusNumber() : null,
                "Not assigned"
        );
        String boardingStop = firstNonBlank(
                reg != null ? reg.getPickupStop() : null,
                student != null ? student.getPickupStopName() : null,
                "Not set"
        );

        String feeStatus = "Not Paid";
        if (feePayments != null && !feePayments.isEmpty()) {
            String delivery = feePayments.get(0).getEmailDeliveryStatus();
            feeStatus = "SENT_VIA_SMTP".equalsIgnoreCase(delivery) ? "Submitted (Email Sent)" : "Receipt Submitted";
        }

        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("fullName", fullName);
        profile.put("firstName", firstName);
        profile.put("avatarInitial", avatarInitial);
        profile.put("usnOrRoll", usnOrRoll);
        profile.put("department", department);
        profile.put("email", email);
        profile.put("phone", phone);
        profile.put("username", username);
        profile.put("bus", busNumber);
        profile.put("boardingStop", boardingStop);
        profile.put("feeStatus", feeStatus);
        return profile;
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
