package edu.pesit.bustracker.dao;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Repository
public class SystemSettingsDao {

    private final JdbcTemplate jdbcTemplate;

    public SystemSettingsDao(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Map<String, String> getSettingsMap() {
        Map<String, String> settings = new LinkedHashMap<>();
        settings.put("school_name", "PES Vidya Mandir & PU College");
        settings.put("school_office_phone", "+91-8182-220100");
        settings.put("transport_admin_phone", "+91-94480-11220");
        settings.put("gps_stale_seconds", "60");
        settings.put("delay_threshold_minutes", "5");

        try {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT setting_key, setting_value FROM system_settings");
            for (Map<String, Object> r : rows) {
                if (r.get("setting_key") != null && r.get("setting_value") != null) {
                    settings.put(r.get("setting_key").toString(), r.get("setting_value").toString());
                }
            }
        } catch (Exception ignored) {}
        return settings;
    }

    public int getIntSetting(String key, int defaultValue) {
        String raw = getSettingsMap().get(key);
        if (raw == null || raw.isBlank()) return defaultValue;
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    public void saveSetting(String key, String value) {
        if (key == null || key.isBlank() || value == null) return;
        jdbcTemplate.update("""
            INSERT INTO system_settings (setting_key, setting_value)
            VALUES (?, ?)
            ON DUPLICATE KEY UPDATE setting_value = VALUES(setting_value)
        """, key.trim(), value.trim());
    }
}
