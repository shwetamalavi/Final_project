package edu.pesit.bustracker.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.json.JsonParser;
import org.springframework.boot.json.JsonParserFactory;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/**
 * Fast2SMS OTP delivery provider with an explicit opt-in dev console fallback.
 * Reads FAST2SMS_API_KEY via {@code app.sms.api-key} in application.properties.
 */
@Service
public class Fast2SmsService implements SmsService {

    private static final String FAST2SMS_ENDPOINT = "https://www.fast2sms.com/dev/bulkV2";

    @Value("${app.sms.api-key:}")
    private String apiKey;

    @Value("${app.sms.route:otp}")
    private String smsRoute;

    @Value("${app.sms.dev-console-otp:false}")
    private boolean devConsoleOtp;

    private final JsonParser jsonParser = JsonParserFactory.getJsonParser();
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .build();

    @Override
    public boolean isProviderConfigured() {
        return apiKey != null && !apiKey.isBlank();
    }

    private static String escapeJson(String val) {
        if (val == null) return "";
        return val.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    @Override
    public boolean sendOtpSms(String phone10, String otp, String purpose) {
        if (phone10 == null || !phone10.matches("\\d{10}") || otp == null || otp.isBlank()) {
            return false;
        }

        if (isProviderConfigured()) {
            try {
                String route = (smsRoute != null && !smsRoute.isBlank()) ? smsRoute.trim() : "otp";
                String jsonBody = "{\"route\":\"" + escapeJson(route) + "\","
                        + "\"variables_values\":\"" + escapeJson(otp) + "\","
                        + "\"numbers\":\"" + escapeJson(phone10) + "\"}";

                HttpRequest req = HttpRequest.newBuilder()
                        .uri(URI.create(FAST2SMS_ENDPOINT))
                        .timeout(Duration.ofSeconds(10))
                        .header("authorization", apiKey.trim())
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
                        .build();

                HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
                if (res.statusCode() >= 200 && res.statusCode() < 300) {
                    Map<String, Object> parsed = jsonParser.parseMap(res.body());
                    Object okObj = parsed.get("return");
                    if (Boolean.TRUE.equals(okObj) || "true".equalsIgnoreCase(String.valueOf(okObj))) {
                        return true;
                    }
                    System.err.println("[SMS] Fast2SMS rejected request: HTTP " + res.statusCode());
                    return false;
                }
                System.err.println("[SMS] Fast2SMS HTTP error: " + res.statusCode());
                return false;
            } catch (Exception e) {
                System.err.println("[SMS] Fast2SMS delivery exception: " + e.getMessage());
                return false;
            }
        }

        if (devConsoleOtp) {
            System.out.println("[DEV-ONLY SMS CONSOLE] [" + purpose + "] OTP for +91" + phone10 + " => " + otp);
            return true;
        }

        System.out.println("[SMS] FAST2SMS_API_KEY not set and app.sms.dev-console-otp=false; OTP SMS skipped.");
        return false;
    }
}
