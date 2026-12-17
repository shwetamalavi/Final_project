package edu.pesit.bustracker.service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

/** Confirms an MSG91 OTP widget access token on the server. */
@Component
public class Msg91Verifier {

    private static final String URL = "https://control.msg91.com/api/v5/widget/verifyAccessToken";

    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private volatile String lastErrorCode = "";

    public String getLastErrorCode() {
        return lastErrorCode;
    }

    public boolean isConfigured() {
        String key = System.getenv("MSG91_AUTHKEY");
        return key != null && !key.isBlank();
    }

    /** True only if MSG91 accepts the token AND it was issued for this mobile number. */
    public boolean verifiedFor(String accessToken, String phone10) {
        lastErrorCode = "";
        try {
            String body = mapper.writeValueAsString(Map.of(
                    "authkey", System.getenv("MSG91_AUTHKEY").trim(),
                    "access-token", accessToken));
            HttpRequest request = HttpRequest.newBuilder(URI.create(URL))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            JsonNode json = mapper.readTree(response.body());
            if (response.statusCode() != 200 || !"success".equalsIgnoreCase(json.path("type").asString(""))) {
                lastErrorCode = json.path("code").asString("");
                System.out.println("[MSG91] Token rejected (HTTP " + response.statusCode() + "): "
                        + json.path("message").asString("") + " " + lastErrorCode);
                return false;
            }
            for (String field : new String[]{"message", "mobile", "identifier"}) {
                String digits = json.path(field).asString("").replaceAll("[^0-9]", "");
                if (digits.equals("91" + phone10) || digits.equals(phone10)) {
                    return true;
                }
            }
            StringBuilder names = new StringBuilder();
            json.propertyNames().forEach(n -> names.append(n).append(' '));
            System.out.println("[MSG91] Token is valid but the mobile number did not match. Response fields: " + names);
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            System.out.println("[MSG91] Verification call failed: " + e.getClass().getSimpleName());
            return false;
        }
    }
}
