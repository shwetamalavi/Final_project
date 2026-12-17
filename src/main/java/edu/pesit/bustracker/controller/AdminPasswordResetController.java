package edu.pesit.bustracker.controller;

import edu.pesit.bustracker.model.AdminAccount;
import edu.pesit.bustracker.service.AdminAuthService;
import edu.pesit.bustracker.service.AdminPasswordResetService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

@Controller
public class AdminPasswordResetController {

    public static final String SESSION_ADMIN_CSRF_TOKEN = "ADMIN_RESET_CSRF_TOKEN";

    private final AdminPasswordResetService resetService;
    private final AdminAuthService adminAuthService;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    public AdminPasswordResetController(AdminPasswordResetService resetService,
                                        AdminAuthService adminAuthService) {
        this.resetService = resetService;
        this.adminAuthService = adminAuthService;
    }

    public static String ensureAdminCsrfToken(HttpSession session) {
        Object existing = session.getAttribute(SESSION_ADMIN_CSRF_TOKEN);
        if (existing instanceof String s && !s.isBlank()) {
            return s;
        }
        byte[] bytes = new byte[24];
        SECURE_RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        session.setAttribute(SESSION_ADMIN_CSRF_TOKEN, token);
        return token;
    }

    private static boolean isValidCsrf(HttpServletRequest request, HttpSession session) {
        if (session == null) return false;
        Object expectedObj = session.getAttribute(SESSION_ADMIN_CSRF_TOKEN);
        if (!(expectedObj instanceof String expected) || expected.isBlank()) {
            return false;
        }
        String provided = request.getHeader("X-CSRF-Token");
        if (provided == null || provided.isBlank()) {
            provided = request.getParameter("_csrf");
        }
        if (provided == null || provided.isBlank()) {
            return false;
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                provided.trim().getBytes(StandardCharsets.UTF_8));
    }

    @PostMapping(value = "/admin/forgot-password", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    public ResponseEntity<Map<String, Object>> requestAdminPasswordReset(
            @RequestBody(required = false) Map<String, Object> payload,
            HttpServletRequest request,
            HttpSession session) {
        if (!isValidCsrf(request, session)) {
            return ResponseEntity.status(403).contentType(MediaType.APPLICATION_JSON).body(Map.of(
                    "success", false,
                    "error", "Security token expired. Please refresh the page and try again."));
        }
        String identifier = "";
        if (payload != null) {
            if (payload.get("identifier") != null) {
                identifier = String.valueOf(payload.get("identifier"));
            } else if (payload.get("email") != null) {
                identifier = String.valueOf(payload.get("email"));
            }
        }
        String clientIp = extractClientIp(request);

        Map<String, Object> result = new LinkedHashMap<>(resetService.requestReset(identifier, clientIp));
        int status = result.remove("status") instanceof Number n ? n.intValue() : 200;
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(result);
    }

    @GetMapping({"/reset-password", "/admin/reset-password"})
    public String showResetPasswordPage(@RequestParam(value = "token", required = false) String token,
                                        HttpSession session,
                                        Model model) {
        String csrf = ensureAdminCsrfToken(session);
        boolean valid = resetService.isTokenValid(token);
        model.addAttribute("admin_csrf_token", csrf);
        model.addAttribute("token", token != null ? token.trim() : "");
        model.addAttribute("token_valid", valid);
        model.addAttribute("expiry_minutes", AdminPasswordResetService.TOKEN_EXPIRY_MINUTES);
        return "admin_reset_password";
    }

    @PostMapping(value = {"/reset-password", "/admin/reset-password"}, produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    public ResponseEntity<Map<String, Object>> handleResetPassword(
            @RequestBody(required = false) Map<String, Object> payload,
            HttpServletRequest request,
            HttpSession session) {
        if (!isValidCsrf(request, session)) {
            return ResponseEntity.status(403).contentType(MediaType.APPLICATION_JSON).body(Map.of(
                    "success", false,
                    "error", "Security token expired. Please refresh the page and try again."));
        }

        String token = (payload != null && payload.get("token") != null) ? String.valueOf(payload.get("token")) : "";
        String newPassword = (payload != null && payload.get("new_password") != null) ? String.valueOf(payload.get("new_password")) : "";
        String confirmPassword = (payload != null && payload.get("confirm_password") != null) ? String.valueOf(payload.get("confirm_password")) : "";

        Map<String, Object> result = new LinkedHashMap<>(resetService.resetPassword(token, newPassword, confirmPassword));
        int status = result.remove("status") instanceof Number n ? n.intValue() : 200;

        if (Boolean.TRUE.equals(result.get("success")) && session != null) {
            try { session.invalidate(); } catch (Exception ignored) {}
        }
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(result);
    }

    @PostMapping(value = "/admin/profile/email-change", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    public ResponseEntity<Map<String, Object>> requestAdminEmailChange(
            @RequestBody(required = false) Map<String, Object> payload,
            HttpServletRequest request,
            HttpSession session) {
        AdminAccount currentAdmin = adminAuthService.requireActiveAdmin(session);
        if (currentAdmin == null) {
            return ResponseEntity.status(401).contentType(MediaType.APPLICATION_JSON).body(Map.of(
                    "success", false,
                    "error", "Please sign in as an active Admin."));
        }
        if (!isValidCsrf(request, session)) {
            return ResponseEntity.status(403).contentType(MediaType.APPLICATION_JSON).body(Map.of(
                    "success", false,
                    "error", "Security token expired. Please refresh the page and try again."));
        }

        String currentPassword = (payload != null && payload.get("current_password") != null)
                ? String.valueOf(payload.get("current_password")) : "";
        String newEmail = (payload != null && payload.get("new_email") != null)
                ? String.valueOf(payload.get("new_email")) : "";

        Map<String, Object> result = new LinkedHashMap<>(
                resetService.requestEmailChange(currentAdmin, currentPassword, newEmail));
        int status = result.remove("status") instanceof Number n ? n.intValue() : 200;
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(result);
    }

    @GetMapping("/admin/verify-email")
    public String verifyAdminEmail(@RequestParam(value = "token", required = false) String token,
                                   HttpSession session,
                                   Model model) {
        Map<String, Object> res = resetService.confirmEmailChange(token);
        boolean success = Boolean.TRUE.equals(res.get("success"));
        if (success && session != null && res.get("email") != null) {
            try {
                if (session.getAttribute("admin_id") != null) {
                    session.setAttribute("email", String.valueOf(res.get("email")));
                }
            } catch (Exception ignored) {}
        }
        model.addAttribute("verified", success);
        model.addAttribute("message", success
                ? String.valueOf(res.get("message"))
                : String.valueOf(res.get("error")));
        return "admin_verify_email";
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    @ResponseBody
    public ResponseEntity<Map<String, Object>> handleBadJson(HttpMessageNotReadableException ex) {
        System.err.println("[AdminReset] Malformed JSON request: " + ex.getMessage());
        return ResponseEntity.badRequest().contentType(MediaType.APPLICATION_JSON).body(Map.of(
                "success", false,
                "error", "Invalid request format. Please refresh and try again."));
    }

    @ExceptionHandler(Exception.class)
    @ResponseBody
    public ResponseEntity<Map<String, Object>> handleUnexpectedError(Exception ex) {
        System.err.println("[AdminReset] Unexpected controller error: " + ex.getMessage());
        ex.printStackTrace(System.err);
        return ResponseEntity.status(500).contentType(MediaType.APPLICATION_JSON).body(Map.of(
                "success", false,
                "error", "Server error while processing request. Please try again."));
    }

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
}
