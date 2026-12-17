package edu.pesit.bustracker.service;

/**
 * Abstraction for dispatching transactional OTP SMS messages (e.g., Fast2SMS / MSG91).
 */
public interface SmsService {

    /**
     * Sends a 6-digit OTP to the given 10-digit Indian mobile number.
     *
     * @param phone10 10-digit mobile number without country code
     * @param otp     6-digit one-time passcode
     * @param purpose human-readable purpose label for dev logging (never sent in API responses)
     * @return true if dispatched via provider or dev console option
     */
    boolean sendOtpSms(String phone10, String otp, String purpose);

    boolean isProviderConfigured();
}
