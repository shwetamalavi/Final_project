package edu.pesit.bustracker.dao;

import edu.pesit.bustracker.model.Driver;
import edu.pesit.bustracker.model.Trip;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Repository
public class SafetyNotificationDao {

    private final JdbcTemplate jdbcTemplate;
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH);

    public SafetyNotificationDao(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Returns all School/PU students assigned to the given trip's route or bus,
     * along with current trip boarding/drop-off status.
     */
    public List<Map<String, Object>> findRosterForTrip(int tripId, int routeId, int busId) {
        String sql = """
            SELECT DISTINCT
                s.id AS student_id,
                su.full_name AS student_name,
                s.roll_number,
                s.category,
                s.grade_or_class,
                s.section,
                COALESCE(ps.id, m.pickup_stop_id, s.pickup_stop_id) AS pickup_stop_id,
                ps.stop_name AS pickup_stop_name,
                COALESCE(ds.id, m.drop_stop_id, s.drop_stop_id) AS drop_stop_id,
                ds.stop_name AS drop_stop_name,
                COALESCE(m.pickup_time, s.pickup_time) AS pickup_time,
                COALESCE(m.drop_time, s.drop_time) AS drop_time,
                bEv.created_at AS boarded_at,
                bEv.confirmed_by_driver_name AS boarded_by,
                dEv.created_at AS dropped_off_at,
                dEv.confirmed_by_driver_name AS dropped_by
            FROM students s
            JOIN users su ON s.user_id = su.id
            LEFT JOIN parent_student_map m ON m.student_id = s.id
            LEFT JOIN bus_stops ps ON ps.id = COALESCE(m.pickup_stop_id, s.pickup_stop_id)
            LEFT JOIN bus_stops ds ON ds.id = COALESCE(m.drop_stop_id, s.drop_stop_id)
            LEFT JOIN trip_student_events bEv ON bEv.trip_id = ? AND bEv.student_id = s.id AND bEv.event_type = 'BOARDED'
            LEFT JOIN trip_student_events dEv ON dEv.trip_id = ? AND dEv.student_id = s.id AND dEv.event_type = 'DROPPED_OFF'
            WHERE s.category IN ('school', 'pu')
              AND (
                  s.assigned_route_id = ?
                  OR m.assigned_route_id = ?
                  OR (s.assigned_route_id IS NULL AND (s.assigned_bus_id = ? OR m.assigned_bus_id = ?))
              )
            ORDER BY su.full_name ASC
        """;
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql, tripId, tripId, routeId, routeId, busId, busId);
        for (Map<String, Object> r : rows) {
            boolean boarded = r.get("boarded_at") != null;
            boolean dropped = r.get("dropped_off_at") != null;
            r.put("safety_status", dropped ? "DROPPED_OFF" : (boarded ? "BOARDED" : "NOT_BOARDED"));
        }
        return rows;
    }

    public boolean isStudentAssignedToTrip(int studentId, int routeId, int busId) {
        Integer cnt = jdbcTemplate.queryForObject("""
            SELECT COUNT(DISTINCT s.id)
            FROM students s
            LEFT JOIN parent_student_map m ON m.student_id = s.id
            WHERE s.id = ?
              AND s.category IN ('school', 'pu')
              AND (
                  s.assigned_route_id = ?
                  OR m.assigned_route_id = ?
                  OR (s.assigned_route_id IS NULL AND (s.assigned_bus_id = ? OR m.assigned_bus_id = ?))
              )
        """, Integer.class, studentId, routeId, routeId, busId, busId);
        return cnt != null && cnt > 0;
    }

    public Map<String, Object> findSafetyStatusForStudentOnTrip(Integer tripId, int studentId) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "NOT_BOARDED");
        out.put("boarded_at", null);
        out.put("dropped_off_at", null);
        out.put("confirmed_by", null);
        if (tripId == null) return out;

        List<Map<String, Object>> events = jdbcTemplate.queryForList("""
            SELECT event_type, stop_name, confirmed_by_driver_name, created_at
            FROM trip_student_events
            WHERE trip_id = ? AND student_id = ?
            ORDER BY created_at ASC
        """, tripId, studentId);

        for (Map<String, Object> ev : events) {
            String type = String.valueOf(ev.get("event_type"));
            if ("BOARDED".equals(type)) {
                out.put("status", "BOARDED");
                out.put("boarded_at", ev.get("created_at") != null ? ev.get("created_at").toString() : null);
                out.put("boarded_stop", ev.get("stop_name"));
                out.put("confirmed_by", ev.get("confirmed_by_driver_name"));
            } else if ("DROPPED_OFF".equals(type)) {
                out.put("status", "DROPPED_OFF");
                out.put("dropped_off_at", ev.get("created_at") != null ? ev.get("created_at").toString() : null);
                out.put("dropped_stop", ev.get("stop_name"));
                out.put("confirmed_by", ev.get("confirmed_by_driver_name"));
            }
        }
        return out;
    }

    @Transactional
    public Map<String, Object> confirmStudentSafetyEvent(Trip trip, Driver driver, int studentId,
                                                         String eventTypeRaw, Double lat, Double lon, String notes) {
        String eventType = (eventTypeRaw != null) ? eventTypeRaw.trim().toUpperCase(Locale.ENGLISH) : "";
        if (!"BOARDED".equals(eventType) && !"DROPPED_OFF".equals(eventType)) {
            throw new IllegalArgumentException("Invalid safety event type. Must be BOARDED or DROPPED_OFF.");
        }
        if (trip == null || !"active".equalsIgnoreCase(trip.getStatus())) {
            throw new IllegalStateException("Safety confirmation requires an active trip.");
        }
        if (driver == null || !driver.getId().equals(trip.getDriverId())) {
            throw new SecurityException("Only the authenticated driver assigned to this active trip can confirm boarding or drop-off.");
        }
        if (!isStudentAssignedToTrip(studentId, trip.getRouteId(), trip.getBusId())) {
            throw new SecurityException("Student #" + studentId + " is not assigned to this bus or route.");
        }

        // Enforce sequence & prevent duplicate events
        Integer dupCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM trip_student_events WHERE trip_id = ? AND student_id = ? AND event_type = ?",
                Integer.class, trip.getId(), studentId, eventType);
        if (dupCount != null && dupCount > 0) {
            throw new IllegalStateException("Duplicate confirmation blocked: Student already marked " + eventType + " on trip #" + trip.getId() + ".");
        }

        if ("DROPPED_OFF".equals(eventType)) {
            Integer boardedCount = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM trip_student_events WHERE trip_id = ? AND student_id = ? AND event_type = 'BOARDED'",
                    Integer.class, trip.getId(), studentId);
            if (boardedCount == null || boardedCount == 0) {
                throw new IllegalArgumentException("Cannot confirm drop-off before child boarding is confirmed on this trip.");
            }
        }

        // Resolve student name and stop for this event
        List<Map<String, Object>> stuRows = jdbcTemplate.queryForList("""
            SELECT su.full_name AS student_name,
                   COALESCE(m.pickup_stop_id, s.pickup_stop_id) AS pickup_stop_id,
                   ps.stop_name AS pickup_stop_name,
                   COALESCE(m.drop_stop_id, s.drop_stop_id) AS drop_stop_id,
                   ds.stop_name AS drop_stop_name
            FROM students s
            JOIN users su ON s.user_id = su.id
            LEFT JOIN parent_student_map m ON m.student_id = s.id
            LEFT JOIN bus_stops ps ON ps.id = COALESCE(m.pickup_stop_id, s.pickup_stop_id)
            LEFT JOIN bus_stops ds ON ds.id = COALESCE(m.drop_stop_id, s.drop_stop_id)
            WHERE s.id = ?
            LIMIT 1
        """, studentId);
        if (stuRows.isEmpty()) {
            throw new IllegalArgumentException("Student not found.");
        }
        Map<String, Object> stuInfo = stuRows.get(0);
        String studentName = String.valueOf(stuInfo.get("student_name"));
        Integer stopId = "BOARDED".equals(eventType)
                ? (stuInfo.get("pickup_stop_id") instanceof Number n ? n.intValue() : null)
                : (stuInfo.get("drop_stop_id") instanceof Number n ? n.intValue() : null);
        String stopName = "BOARDED".equals(eventType)
                ? (stuInfo.get("pickup_stop_name") != null ? stuInfo.get("pickup_stop_name").toString() : trip.getSource())
                : (stuInfo.get("drop_stop_name") != null ? stuInfo.get("drop_stop_name").toString() : trip.getDestination());

        try {
            jdbcTemplate.update("""
                INSERT INTO trip_student_events
                (trip_id, bus_id, route_id, student_id, driver_id, driver_user_id, event_type,
                 stop_id, stop_name, confirmed_by_driver_name, notes, latitude, longitude)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """,
                trip.getId(), trip.getBusId(), trip.getRouteId(), studentId, driver.getId(), driver.getUserId(),
                eventType, stopId, stopName, driver.getFullName(),
                (notes != null && !notes.isBlank()) ? notes.trim() : null,
                lat != null ? BigDecimal.valueOf(lat) : null,
                lon != null ? BigDecimal.valueOf(lon) : null
            );
        } catch (DuplicateKeyException dk) {
            throw new IllegalStateException("Duplicate confirmation blocked.");
        }

        // Notify all authorized parents linked to this student
        String timeStr = LocalTime.now().format(TIME_FMT);
        String notifType = "BOARDED".equals(eventType) ? "CHILD_BOARDED" : "CHILD_DROPPED_OFF";
        String title = "BOARDED".equals(eventType)
                ? studentName + " Boarded School Bus"
                : studentName + " Safely Dropped Off";
        String msg = "BOARDED".equals(eventType)
                ? "Your child " + studentName + " has boarded school bus " + trip.getBusNumber() + " at " + timeStr
                    + (stopName != null ? " (" + stopName + ")." : ".")
                : "Your child " + studentName + " has safely reached the assigned drop-off stop"
                    + (stopName != null ? " (" + stopName + ")" : "") + " at " + timeStr + ".";
        String icon = "BOARDED".equals(eventType) ? "shield-check" : "flag-checkered";

        List<Integer> parentIds = jdbcTemplate.query(
                "SELECT DISTINCT parent_id FROM parent_student_map WHERE student_id = ?",
                (rs, rn) -> rs.getInt("parent_id"), studentId);
        for (Integer pid : parentIds) {
            insertNotificationRespectingPrefs(
                    pid, studentId, trip.getId(), trip.getBusId(),
                    notifType, title, msg, icon,
                    "trip:" + trip.getId() + ":" + eventType + ":" + studentId
            );
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("success", true);
        res.put("student_id", studentId);
        res.put("student_name", studentName);
        res.put("event_type", eventType);
        res.put("stop_name", stopName);
        res.put("confirmed_by", driver.getFullName());
        res.put("time_label", timeStr);
        return res;
    }

    public List<Map<String, Object>> findSafetyHistoryForStudent(int studentId, int limit) {
        return jdbcTemplate.queryForList("""
            SELECT
                t.id AS trip_id,
                b.bus_number,
                r.route_name,
                DATE(COALESCE(bEv.created_at, dEv.created_at)) AS journey_date,
                bEv.created_at AS boarded_at,
                bEv.stop_name AS boarding_stop,
                bEv.confirmed_by_driver_name AS boarded_by_driver,
                dEv.created_at AS dropped_off_at,
                dEv.stop_name AS drop_stop,
                dEv.confirmed_by_driver_name AS dropped_by_driver,
                CASE
                    WHEN dEv.id IS NOT NULL THEN 'DROPPED_OFF'
                    WHEN bEv.id IS NOT NULL THEN 'BOARDED'
                    ELSE 'UNKNOWN'
                END AS confirmation_status
            FROM (
                SELECT DISTINCT trip_id, student_id
                FROM trip_student_events
                WHERE student_id = ?
            ) keys_tbl
            JOIN trips t ON keys_tbl.trip_id = t.id
            JOIN buses b ON t.bus_id = b.id
            JOIN routes r ON t.route_id = r.id
            LEFT JOIN trip_student_events bEv ON bEv.trip_id = t.id AND bEv.student_id = keys_tbl.student_id AND bEv.event_type = 'BOARDED'
            LEFT JOIN trip_student_events dEv ON dEv.trip_id = t.id AND dEv.student_id = keys_tbl.student_id AND dEv.event_type = 'DROPPED_OFF'
            ORDER BY COALESCE(dEv.created_at, bEv.created_at) DESC
            LIMIT ?
        """, studentId, limit);
    }

    public List<Map<String, Object>> findAllSchoolPuSafetyEvents(int limit) {
        return jdbcTemplate.queryForList("""
            SELECT e.*, su.full_name AS student_name, s.roll_number, s.category,
                   b.bus_number, r.route_name
            FROM trip_student_events e
            JOIN students s ON e.student_id = s.id
            JOIN users su ON s.user_id = su.id
            JOIN buses b ON e.bus_id = b.id
            JOIN routes r ON e.route_id = r.id
            WHERE s.category IN ('school', 'pu')
            ORDER BY e.created_at DESC, e.id DESC
            LIMIT ?
        """, limit);
    }

    public void notifyParentsOnTripLifecycle(Trip trip, String notifType, String title, String message,
                                             String iconKey, String dedupKey) {
        if (trip == null || trip.getRouteId() == null) return;
        List<Map<String, Object>> links = jdbcTemplate.queryForList("""
            SELECT DISTINCT m.parent_id, m.student_id
            FROM parent_student_map m
            JOIN students s ON m.student_id = s.id
            WHERE s.category IN ('school', 'pu')
              AND (m.assigned_route_id = ? OR s.assigned_route_id = ? OR m.assigned_bus_id = ? OR s.assigned_bus_id = ?)
        """, trip.getRouteId(), trip.getRouteId(), trip.getBusId(), trip.getBusId());

        for (Map<String, Object> row : links) {
            Integer pid = row.get("parent_id") instanceof Number n ? n.intValue() : null;
            Integer sid = row.get("student_id") instanceof Number n ? n.intValue() : null;
            if (pid != null) {
                insertNotificationRespectingPrefs(
                        pid, sid, trip.getId(), trip.getBusId(),
                        notifType, title, message, iconKey,
                        dedupKey + (sid != null ? ":" + sid : "")
                );
            }
        }
    }

    public void insertNotificationRespectingPrefs(int parentId, Integer studentId, Integer tripId, Integer busId,
                                                  String notifType, String title, String message,
                                                  String iconKey, String dedupKey) {
        try {
            List<Map<String, Object>> prefRows = jdbcTemplate.queryForList(
                    "SELECT notify_trip_started, notify_approaching, notify_boarding_dropoff, notify_delay_gps, approval_status FROM parents WHERE id = ?",
                    parentId);
            if (prefRows.isEmpty()) return;
            Map<String, Object> p = prefRows.get(0);
            String apStatus = p.get("approval_status") != null ? p.get("approval_status").toString() : "APPROVED";
            if (!"APPROVED".equalsIgnoreCase(apStatus)) return;

            boolean allow = switch (notifType) {
                case "TRIP_STARTED", "TRIP_COMPLETED" -> Boolean.TRUE.equals(p.get("notify_trip_started"));
                case "APPROACHING_PICKUP", "APPROACHING_DROP" -> Boolean.TRUE.equals(p.get("notify_approaching"));
                case "CHILD_BOARDED", "CHILD_DROPPED_OFF" -> Boolean.TRUE.equals(p.get("notify_boarding_dropoff"));
                case "BUS_DELAYED", "GPS_UNAVAILABLE" -> Boolean.TRUE.equals(p.get("notify_delay_gps"));
                default -> true;
            };
            if (!allow) return;

            jdbcTemplate.update("""
                INSERT IGNORE INTO parent_notifications
                (parent_id, student_id, trip_id, bus_id, notif_type, title, message, icon_key, dedup_key)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            """, parentId, studentId, tripId, busId, notifType, title, message, iconKey, dedupKey);
        } catch (Exception ignored) {}
    }

    public List<Map<String, Object>> findNotificationsByParentId(int parentId, int limit) {
        return jdbcTemplate.queryForList("""
            SELECT n.*, su.full_name AS student_name, b.bus_number
            FROM parent_notifications n
            LEFT JOIN students s ON n.student_id = s.id
            LEFT JOIN users su ON s.user_id = su.id
            LEFT JOIN buses b ON n.bus_id = b.id
            WHERE n.parent_id = ?
            ORDER BY n.created_at DESC, n.id DESC
            LIMIT ?
        """, parentId, limit);
    }

    public int countUnreadNotifications(int parentId) {
        Integer c = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM parent_notifications WHERE parent_id = ? AND is_read = FALSE",
                Integer.class, parentId);
        return c != null ? c : 0;
    }

    public void markNotificationRead(int notifId, int parentId) {
        jdbcTemplate.update(
                "UPDATE parent_notifications SET is_read = TRUE, read_at = CURRENT_TIMESTAMP WHERE id = ? AND parent_id = ?",
                notifId, parentId);
    }

    public void markAllNotificationsRead(int parentId) {
        jdbcTemplate.update(
                "UPDATE parent_notifications SET is_read = TRUE, read_at = CURRENT_TIMESTAMP WHERE parent_id = ? AND is_read = FALSE",
                parentId);
    }

    public List<Map<String, Object>> findAllAdminNotifications(int limit) {
        return jdbcTemplate.queryForList("""
            SELECT n.*,
                   pu.full_name AS parent_name,
                   p.phone AS parent_phone,
                   su.full_name AS student_name,
                   COALESCE(s.category, 'school') AS student_category,
                   b.bus_number
            FROM parent_notifications n
            JOIN parents p ON n.parent_id = p.id
            JOIN users pu ON p.user_id = pu.id
            LEFT JOIN students s ON n.student_id = s.id
            LEFT JOIN users su ON s.user_id = su.id
            LEFT JOIN buses b ON n.bus_id = b.id
            ORDER BY n.created_at DESC, n.id DESC
            LIMIT ?
        """, limit);
    }

    public int sendAdminParentNotification(String scope, Integer parentId, Integer routeId, String category,
                                           String title, String message) {
        if (title == null || title.isBlank() || message == null || message.isBlank()) {
            throw new IllegalArgumentException("Notification title and message are required.");
        }
        String cleanTitle = title.trim();
        String cleanMsg = message.trim();
        String uniqueKey = "admin:" + System.currentTimeMillis() + ":" + UUID.randomUUID().toString().substring(0, 6);

        List<Map<String, Object>> targets = new ArrayList<>();
        if ("PARENT".equalsIgnoreCase(scope) && parentId != null) {
            targets = jdbcTemplate.queryForList("""
                SELECT p.id AS parent_id,
                       (SELECT m.student_id FROM parent_student_map m WHERE m.parent_id = p.id LIMIT 1) AS student_id
                FROM parents p
                WHERE p.id = ? AND p.approval_status = 'APPROVED'
            """, parentId);
        } else if ("ROUTE".equalsIgnoreCase(scope) && routeId != null) {
            targets = jdbcTemplate.queryForList("""
                SELECT DISTINCT m.parent_id, m.student_id
                FROM parent_student_map m
                JOIN parents p ON m.parent_id = p.id
                JOIN students s ON m.student_id = s.id
                WHERE p.approval_status = 'APPROVED'
                  AND COALESCE(m.assigned_route_id, s.assigned_route_id) = ?
            """, routeId);
        } else if ("SCHOOL".equalsIgnoreCase(scope) || "PU".equalsIgnoreCase(scope)
                || ("CATEGORY".equalsIgnoreCase(scope) && ("school".equalsIgnoreCase(category) || "pu".equalsIgnoreCase(category)))) {
            String catVal = ("SCHOOL".equalsIgnoreCase(scope) || "PU".equalsIgnoreCase(scope))
                    ? scope.toLowerCase(Locale.ENGLISH) : category.toLowerCase(Locale.ENGLISH);
            targets = jdbcTemplate.queryForList("""
                SELECT DISTINCT m.parent_id, m.student_id
                FROM parent_student_map m
                JOIN parents p ON m.parent_id = p.id
                JOIN students s ON m.student_id = s.id
                WHERE p.approval_status = 'APPROVED' AND s.category = ?
            """, catVal);
        } else {
            // ALL approved parents
            targets = jdbcTemplate.queryForList("""
                SELECT p.id AS parent_id,
                       (SELECT m.student_id FROM parent_student_map m WHERE m.parent_id = p.id LIMIT 1) AS student_id
                FROM parents p
                WHERE p.approval_status = 'APPROVED'
            """);
        }

        int sent = 0;
        Set<Integer> seenParents = new HashSet<>();
        for (Map<String, Object> t : targets) {
            Integer pid = t.get("parent_id") instanceof Number n ? n.intValue() : null;
            Integer sid = t.get("student_id") instanceof Number n ? n.intValue() : null;
            if (pid == null || !seenParents.add(pid)) continue;
            jdbcTemplate.update("""
                INSERT INTO parent_notifications
                (parent_id, student_id, trip_id, bus_id, notif_type, title, message, icon_key, dedup_key)
                VALUES (?, ?, NULL, NULL, 'ADMIN_NOTICE', ?, ?, 'bullhorn', ?)
            """, pid, sid, cleanTitle, cleanMsg, uniqueKey + ":" + pid);
            sent++;
        }
        return sent;
    }

    public List<Map<String, Object>> findRecentActivityTimeline(int limit) {
        List<Map<String, Object>> items = new ArrayList<>();
        try {
            List<Map<String, Object>> safety = jdbcTemplate.queryForList("""
                SELECT 'SAFETY' AS kind,
                       e.event_type AS tag,
                       CONCAT(su.full_name, ' ', CASE WHEN e.event_type = 'BOARDED' THEN 'boarded' ELSE 'dropped off' END, ' on ', b.bus_number) AS title,
                       CONCAT('Confirmed by ', e.confirmed_by_driver_name, COALESCE(CONCAT(' at ', e.stop_name), '')) AS detail,
                       e.created_at AS ts,
                       s.category AS category
                FROM trip_student_events e
                JOIN students s ON e.student_id = s.id
                JOIN users su ON s.user_id = su.id
                JOIN buses b ON e.bus_id = b.id
                WHERE s.category IN ('school', 'pu')
                ORDER BY e.created_at DESC
                LIMIT 10
            """);
            items.addAll(safety);

            List<Map<String, Object>> trips = jdbcTemplate.queryForList("""
                SELECT 'TRIP' AS kind,
                       UPPER(t.status) AS tag,
                       CONCAT('Trip #', t.id, ' · ', b.bus_number, ' (', r.route_name, ')') AS title,
                       CONCAT('Driver: ', u.full_name) AS detail,
                       COALESCE(t.end_time, t.start_time) AS ts,
                       r.category AS category
                FROM trips t
                JOIN buses b ON t.bus_id = b.id
                JOIN routes r ON t.route_id = r.id
                JOIN drivers d ON t.driver_id = d.id
                JOIN users u ON d.user_id = u.id
                WHERE r.category IN ('school', 'pu') OR b.category IN ('school', 'pu')
                ORDER BY COALESCE(t.end_time, t.start_time) DESC
                LIMIT 10
            """);
            items.addAll(trips);

            List<Map<String, Object>> assigns = jdbcTemplate.queryForList("""
                SELECT 'ASSIGNMENT' AS kind,
                       h.action_type AS tag,
                       CONCAT(h.action_type, ' on ', r.route_name) AS title,
                       COALESCE(h.reason, 'Route fleet updated') AS detail,
                       h.created_at AS ts,
                       r.category AS category
                FROM route_assignments_history h
                JOIN routes r ON h.route_id = r.id
                WHERE r.category IN ('school', 'pu')
                ORDER BY h.created_at DESC
                LIMIT 10
            """);
            items.addAll(assigns);

            items.sort((a, b) -> {
                Object ta = a.get("ts");
                Object tb = b.get("ts");
                if (ta == null && tb == null) return 0;
                if (ta == null) return 1;
                if (tb == null) return -1;
                return tb.toString().compareTo(ta.toString());
            });
            if (items.size() > limit) {
                return items.subList(0, limit);
            }
        } catch (Exception ignored) {}
        return items;
    }
}
