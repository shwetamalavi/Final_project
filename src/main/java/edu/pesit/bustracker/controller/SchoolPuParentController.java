package edu.pesit.bustracker.controller;

import edu.pesit.bustracker.dao.*;
import edu.pesit.bustracker.model.*;
import edu.pesit.bustracker.service.HaversineService;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.*;

@Controller
@RequestMapping("/school-pu/parent")
public class SchoolPuParentController {

    private final ParentDao parentDao;
    private final BusDao busDao;
    private final RouteDao routeDao;
    private final LocationDao locationDao;
    private final RouteAssignmentDao routeAssignmentDao;
    private final SafetyNotificationDao safetyNotificationDao;
    private final SystemSettingsDao systemSettingsDao;
    private final HaversineService haversineService;

    public SchoolPuParentController(ParentDao parentDao, BusDao busDao, RouteDao routeDao,
                                    LocationDao locationDao, RouteAssignmentDao routeAssignmentDao,
                                    SafetyNotificationDao safetyNotificationDao,
                                    SystemSettingsDao systemSettingsDao,
                                    HaversineService haversineService) {
        this.parentDao = parentDao;
        this.busDao = busDao;
        this.routeDao = routeDao;
        this.locationDao = locationDao;
        this.routeAssignmentDao = routeAssignmentDao;
        this.safetyNotificationDao = safetyNotificationDao;
        this.systemSettingsDao = systemSettingsDao;
        this.haversineService = haversineService;
    }

    /**
     * Resolves an authenticated, School-Admin-approved Parent from the HTTP session.
     * Returns null if unauthenticated, not a parent, or account suspended/pending approval.
     */
    private Parent resolveAuthorizedParent(HttpSession session) {
        if (session == null) return null;
        String role = (String) session.getAttribute("role");
        Integer userId = (Integer) session.getAttribute("user_id");
        if (role == null || !"parent".equalsIgnoreCase(role) || userId == null) {
            return null;
        }
        Parent parent = parentDao.findByUserId(userId);
        if (parent == null || !Boolean.TRUE.equals(parent.getIsActive())) {
            return null;
        }
        if (!"APPROVED".equalsIgnoreCase(parent.getApprovalStatus())) {
            return null;
        }
        // Restrict linked children to School/PU records strictly
        if (parent.getChildren() != null) {
            List<ParentStudentMap> spChildren = parent.getChildren().stream()
                    .filter(c -> RouteAssignmentDao.isSchoolOrPuCategory(c.getStudentCategory()))
                    .toList();
            parent.setChildren(spChildren);
        }
        return parent;
    }

    private ParentStudentMap resolveOwnedChildMap(Parent parent, Integer mapId) {
        if (parent == null || parent.getChildren() == null || parent.getChildren().isEmpty()) {
            return null;
        }
        if (mapId == null) {
            return parent.getChildren().get(0);
        }
        return parent.getChildren().stream()
                .filter(c -> mapId.equals(c.getId()) && parent.getId().equals(c.getParentId()))
                .findFirst()
                .orElse(null);
    }

    private LocalDateTime parseScheduledTimeToday(String rawTime) {
        if (rawTime == null || rawTime.isBlank()) return null;
        String clean = rawTime.trim().toUpperCase(Locale.ENGLISH);
        String[] patterns = {"h:mm a", "hh:mm a", "H:mm", "HH:mm"};
        for (String p : patterns) {
            try {
                DateTimeFormatter fmt = new DateTimeFormatterBuilder()
                        .parseCaseInsensitive()
                        .appendPattern(p)
                        .toFormatter(Locale.ENGLISH);
                LocalTime lt = LocalTime.parse(clean, fmt);
                return LocalDate.now().atTime(lt);
            } catch (Exception ignored) {}
        }
        return null;
    }

    private Map<String, Object> buildLiveChildStatus(Parent parent, ParentStudentMap childMap) {
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("success", true);
        resp.put("map_id", childMap.getId());
        resp.put("student_id", childMap.getStudentId());
        resp.put("student_name", childMap.getStudentName());
        resp.put("student_roll_number", childMap.getStudentRollNumber());
        resp.put("student_category", childMap.getStudentCategory());
        resp.put("student_grade", childMap.getStudentGrade());
        resp.put("student_section", childMap.getStudentSection());
        resp.put("school_name", childMap.getSchoolName());
        resp.put("relationship", childMap.getRelationship());
        resp.put("pickup_stop_name", childMap.getPickupStopName());
        resp.put("pickup_stop_lat", childMap.getPickupStopLat());
        resp.put("pickup_stop_lon", childMap.getPickupStopLon());
        resp.put("pickup_time", childMap.getPickupTime());
        resp.put("drop_stop_name", childMap.getDropStopName());
        resp.put("drop_stop_lat", childMap.getDropStopLat());
        resp.put("drop_stop_lon", childMap.getDropStopLon());
        resp.put("drop_time", childMap.getDropTime());
        resp.put("route_id", childMap.getAssignedRouteId());
        resp.put("route_name", childMap.getRouteName());

        // Check active schedule/temporary bus replacement notice on this route
        String scheduleChangeNotice = null;
        if (childMap.getAssignedRouteId() != null) {
            Map<String, Object> temp = routeAssignmentDao.findActiveTemporaryByRoute().get(childMap.getAssignedRouteId());
            if (temp != null) {
                scheduleChangeNotice = "Temporary replacement active until " + temp.get("effective_to")
                        + (childMap.getBusNumber() != null ? " — Bus " + childMap.getBusNumber() : "")
                        + (childMap.getDriverName() != null ? " (Driver: " + childMap.getDriverName() + ")" : "");
            }
        }
        resp.put("schedule_change_notice", scheduleChangeNotice);

        List<BusStop> stops = childMap.getAssignedRouteId() != null
                ? routeDao.findStopsByRouteId(childMap.getAssignedRouteId())
                : List.of();
        List<Map<String, Object>> stopsPayload = new ArrayList<>();
        for (BusStop st : stops) {
            Map<String, Object> sp = new LinkedHashMap<>();
            sp.put("id", st.getId());
            sp.put("stop_name", st.getStopName());
            sp.put("latitude", st.getLatitude());
            sp.put("longitude", st.getLongitude());
            sp.put("stop_order", st.getStopOrder());
            sp.put("scheduled_time", st.getScheduledTime());
            stopsPayload.add(sp);
        }
        resp.put("route_stops", stopsPayload);

        Integer busId = childMap.getAssignedBusId();
        if (busId == null) {
            resp.put("has_bus", false);
            resp.put("is_active_trip", false);
            resp.put("trip_motion_status", "OFFLINE");
            resp.put("has_location", false);
            resp.put("safety", safetyNotificationDao.findSafetyStatusForStudentOnTrip(null, childMap.getStudentId()));
            resp.put("unread_notifications", safetyNotificationDao.countUnreadNotifications(parent.getId()));
            resp.put("message", "No bus currently assigned to this student.");
            return resp;
        }

        Bus bus = busDao.findById(busId);
        resp.put("has_bus", true);
        resp.put("bus_id", busId);
        resp.put("bus_number", bus != null ? bus.getBusNumber() : childMap.getBusNumber());
        resp.put("bus_name", bus != null ? bus.getBusName() : childMap.getBusName());
        resp.put("bus_category", bus != null ? bus.getCategory() : childMap.getBusCategory());

        boolean activeTripExists = bus != null && bus.getActiveTripId() != null;
        resp.put("is_active_trip", activeTripExists);
        resp.put("active_trip_id", activeTripExists ? bus.getActiveTripId() : null);
        resp.put("driver_name", activeTripExists && bus.getActiveDriverName() != null
                ? bus.getActiveDriverName() : childMap.getDriverName());
        resp.put("driver_phone", activeTripExists && bus.getActiveDriverPhone() != null
                ? bus.getActiveDriverPhone() : childMap.getDriverPhone());
        resp.put("safety", safetyNotificationDao.findSafetyStatusForStudentOnTrip(
                activeTripExists ? bus.getActiveTripId() : null, childMap.getStudentId()));

        if (!activeTripExists) {
            resp.put("trip_motion_status", "OFFLINE");
            resp.put("has_location", false);
            resp.put("is_stale", true);
            resp.put("message", "Bus " + resp.get("bus_number") + " has not started the trip yet.");
            resp.put("unread_notifications", safetyNotificationDao.countUnreadNotifications(parent.getId()));
            return resp;
        }

        long nowMs = System.currentTimeMillis();
        BusLocation loc = locationDao.findLatestLocationByTripId(bus.getActiveTripId(), bus.getId());
        Long fixMs = null;
        Long ageSec = null;
        if (loc != null) {
            if (loc.getFixTimestampMs() != null) {
                fixMs = loc.getFixTimestampMs();
            } else if (loc.getTimestamp() != null) {
                fixMs = loc.getTimestamp().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
            }
            if (fixMs != null) {
                ageSec = Math.max(0L, (nowMs - fixMs) / 1000L);
            }
        }

        int staleSecThreshold = Math.max(20, systemSettingsDao.getIntSetting("gps_stale_seconds", 60));
        int delayMinThreshold = Math.max(1, systemSettingsDao.getIntSetting("delay_threshold_minutes", 5));
        boolean stale = (loc == null || loc.getLatitude() == null || loc.getLongitude() == null || ageSec == null || ageSec >= staleSecThreshold);
        resp.put("is_stale", stale);
        resp.put("updated_at_ms", fixMs);
        resp.put("gps_age_seconds", ageSec);
        resp.put("time_ago", loc != null && loc.getTimeAgo() != null ? loc.getTimeAgo()
                : (ageSec != null ? ageSec + "s ago" : "No GPS signal"));

        if (stale) {
            resp.put("has_location", false);
            resp.put("trip_motion_status", "GPS_UNAVAILABLE");
            resp.put("message", "GPS connection unavailable or outdated. Waiting for fresh GPS from driver.");
            Trip activeTrip = bus.getActiveTripId() != null ? new Trip() : null;
            if (activeTrip != null) {
                activeTrip.setId(bus.getActiveTripId());
                activeTrip.setBusId(bus.getId());
                activeTrip.setBusNumber(bus.getBusNumber());
                activeTrip.setRouteId(childMap.getAssignedRouteId());
                safetyNotificationDao.notifyParentsOnTripLifecycle(
                        activeTrip, "GPS_UNAVAILABLE",
                        "GPS Connection Unavailable",
                        "Live GPS signal from school bus " + bus.getBusNumber() + " is temporarily unavailable.",
                        "wifi-slash",
                        "trip:" + bus.getActiveTripId() + ":GPS_LOST"
                );
            }
        } else {
            double lat = loc.getLatitude().doubleValue();
            double lon = loc.getLongitude().doubleValue();
            double speedKmh = loc.getSpeed() != null ? loc.getSpeed().doubleValue() : 0.0;
            String motion = speedKmh >= 3.0 ? "MOVING" : "STOPPED";

            resp.put("has_location", true);
            resp.put("latitude", loc.getLatitude());
            resp.put("longitude", loc.getLongitude());
            resp.put("speed", loc.getSpeed());
            resp.put("heading", loc.getHeading());
            resp.put("trip_motion_status", motion);

            if (childMap.getPickupStopId() != null && childMap.getPickupStopLat() != null && childMap.getPickupStopLon() != null) {
                double dist = haversineService.calculateDistance(
                        lat, lon, childMap.getPickupStopLat().doubleValue(), childMap.getPickupStopLon().doubleValue());
                Map<String, Object> eta = haversineService.calculateEta(dist, speedKmh > 0 ? speedKmh : null);
                resp.put("pickup_distance_km", String.format(Locale.US, "%.1f", dist));
                resp.put("pickup_eta_text", eta.get("eta_text"));
                resp.put("pickup_minutes", eta.get("minutes"));
                resp.put("is_arriving", dist <= 1.0);
            }

            if (childMap.getDropStopId() != null && childMap.getDropStopLat() != null && childMap.getDropStopLon() != null) {
                double dDist = haversineService.calculateDistance(
                        lat, lon, childMap.getDropStopLat().doubleValue(), childMap.getDropStopLon().doubleValue());
                Map<String, Object> dEta = haversineService.calculateEta(dDist, speedKmh > 0 ? speedKmh : null);
                resp.put("drop_distance_km", String.format(Locale.US, "%.1f", dDist));
                resp.put("drop_eta_text", dEta.get("eta_text"));
                resp.put("drop_minutes", dEta.get("minutes"));
            }

            // Real schedule delay check (ONLY when stop scheduled_time exists)
            for (BusStop st : stops) {
                if (childMap.getPickupStopId() != null && childMap.getPickupStopId().equals(st.getId())
                        && st.getScheduledTime() != null && !st.getScheduledTime().isBlank()) {
                    LocalDateTime sched = parseScheduledTimeToday(st.getScheduledTime());
                    Integer pMins = resp.get("pickup_minutes") instanceof Number n ? n.intValue() : null;
                    if (sched != null) {
                        LocalDateTime projected = pMins != null ? LocalDateTime.now().plusMinutes(pMins) : LocalDateTime.now();
                        long diffMins = Duration.between(sched, projected).toMinutes();
                        if (diffMins > delayMinThreshold) {
                            resp.put("is_delayed", true);
                            resp.put("delay_minutes", diffMins);
                        }
                    }
                    break;
                }
            }
        }

        resp.put("unread_notifications", safetyNotificationDao.countUnreadNotifications(parent.getId()));
        return resp;
    }

    @GetMapping("/dashboard")
    public String dashboard(@RequestParam(value = "child_id", required = false) Integer selectedMapId,
                            HttpSession session, Model model, RedirectAttributes redirectAttributes) {
        Parent parent = resolveAuthorizedParent(session);
        if (parent == null) {
            redirectAttributes.addFlashAttribute("error", "Please sign in with your School-authorized Parent account.");
            return "redirect:/school-pu/login?role=parent";
        }

        routeAssignmentDao.processExpiredTemporaryReplacements();
        parent = parentDao.findByUserId(parent.getUserId());
        if (parent == null || !"APPROVED".equalsIgnoreCase(parent.getApprovalStatus())) {
            redirectAttributes.addFlashAttribute("error", "Parent account is inactive or pending approval.");
            return "redirect:/school-pu/login?role=parent";
        }
        List<ParentStudentMap> children = parent.getChildren() != null
                ? parent.getChildren().stream().filter(c -> RouteAssignmentDao.isSchoolOrPuCategory(c.getStudentCategory())).toList()
                : List.of();
        parent.setChildren(children);

        ParentStudentMap activeChildMap = resolveOwnedChildMap(parent, selectedMapId);
        if (selectedMapId != null && activeChildMap == null) {
            redirectAttributes.addFlashAttribute("error", "Access denied: You may only view your own authorized children.");
            return "redirect:/school-pu/parent/dashboard";
        }

        Map<String, Object> initialSnapshot = activeChildMap != null
                ? buildLiveChildStatus(parent, activeChildMap)
                : Map.of("has_bus", false);

        List<Map<String, Object>> notifications = safetyNotificationDao.findNotificationsByParentId(parent.getId(), 30);
        int unreadCount = safetyNotificationDao.countUnreadNotifications(parent.getId());
        List<Map<String, Object>> safetyHistory = activeChildMap != null
                ? safetyNotificationDao.findSafetyHistoryForStudent(activeChildMap.getStudentId(), 30)
                : List.of();

        Map<String, String> settings = systemSettingsDao.getSettingsMap();
        model.addAttribute("parent", parent);
        model.addAttribute("children", children);
        model.addAttribute("active_child", activeChildMap);
        model.addAttribute("initial_snapshot", initialSnapshot);
        model.addAttribute("notifications", notifications);
        model.addAttribute("unread_notifications", unreadCount);
        model.addAttribute("safety_history", safetyHistory);
        model.addAttribute("school_office_phone", settings.getOrDefault("school_office_phone", "+91-8182-220100"));
        model.addAttribute("transport_admin_phone", settings.getOrDefault("transport_admin_phone", "+91-94480-11220"));
        model.addAttribute("portal_title", settings.getOrDefault("school_name", "TransitX Parent Portal"));

        return "school_pu_parent_dashboard";
    }

    @GetMapping("/api/dashboard")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> apiDashboard(
            @RequestParam(value = "map_id", required = false) Integer mapId,
            HttpSession session) {
        Parent parent = resolveAuthorizedParent(session);
        if (parent == null) {
            return ResponseEntity.status(401).body(Map.of("success", false, "error", "Unauthorized: Approved parent login required."));
        }
        routeAssignmentDao.processExpiredTemporaryReplacements();
        parent = resolveAuthorizedParent(session);
        ParentStudentMap childMap = resolveOwnedChildMap(parent, mapId);
        if (mapId != null && childMap == null) {
            return ResponseEntity.status(403).body(Map.of("success", false, "error", "Access denied: Not authorized for this student."));
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put("parent", Map.of(
                "id", parent.getId(),
                "full_name", parent.getFullName(),
                "email", parent.getEmail(),
                "phone", parent.getPhone(),
                "address", parent.getAddress() != null ? parent.getAddress() : "",
                "school_name", parent.getSchoolName() != null ? parent.getSchoolName() : "PES Vidya Mandir & PU College",
                "approval_status", parent.getApprovalStatus()
        ));
        out.put("children", parent.getChildren());
        out.put("active_child", childMap != null ? buildLiveChildStatus(parent, childMap) : null);
        out.put("notifications", safetyNotificationDao.findNotificationsByParentId(parent.getId(), 30));
        out.put("unread_notifications", safetyNotificationDao.countUnreadNotifications(parent.getId()));
        out.put("safety_history", childMap != null
                ? safetyNotificationDao.findSafetyHistoryForStudent(childMap.getStudentId(), 30)
                : List.of());
        return ResponseEntity.ok(out);
    }

    @GetMapping("/api/children")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> apiChildren(HttpSession session) {
        Parent parent = resolveAuthorizedParent(session);
        if (parent == null) {
            return ResponseEntity.status(401).body(Map.of("success", false, "error", "Unauthorized."));
        }
        routeAssignmentDao.processExpiredTemporaryReplacements();
        parent = resolveAuthorizedParent(session);
        return ResponseEntity.ok(Map.of("success", true, "children", parent.getChildren() != null ? parent.getChildren() : List.of()));
    }

    @GetMapping("/api/track-child-bus")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> trackChildBus(
            @RequestParam("map_id") int mapId,
            HttpSession session) {
        Parent parent = resolveAuthorizedParent(session);
        if (parent == null) {
            return ResponseEntity.status(401).body(Map.of("success", false, "error", "Unauthorized access."));
        }

        routeAssignmentDao.processExpiredTemporaryReplacements();
        parent = resolveAuthorizedParent(session);
        ParentStudentMap childMap = resolveOwnedChildMap(parent, mapId);
        if (childMap == null) {
            return ResponseEntity.status(403).body(Map.of("success", false, "error", "Access denied: You can only track your own linked children."));
        }

        return ResponseEntity.ok(buildLiveChildStatus(parent, childMap));
    }

    @GetMapping("/api/safety-history")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> safetyHistory(
            @RequestParam("map_id") int mapId,
            HttpSession session) {
        Parent parent = resolveAuthorizedParent(session);
        if (parent == null) {
            return ResponseEntity.status(401).body(Map.of("success", false, "error", "Unauthorized."));
        }
        ParentStudentMap childMap = resolveOwnedChildMap(parent, mapId);
        if (childMap == null) {
            return ResponseEntity.status(403).body(Map.of("success", false, "error", "Access denied."));
        }
        List<Map<String, Object>> rows = safetyNotificationDao.findSafetyHistoryForStudent(childMap.getStudentId(), 50);
        return ResponseEntity.ok(Map.of("success", true, "student_name", childMap.getStudentName(), "history", rows));
    }

    @GetMapping("/api/notifications")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> getNotifications(HttpSession session) {
        Parent parent = resolveAuthorizedParent(session);
        if (parent == null) {
            return ResponseEntity.status(401).body(Map.of("success", false, "error", "Unauthorized."));
        }
        List<Map<String, Object>> list = safetyNotificationDao.findNotificationsByParentId(parent.getId(), 50);
        int unread = safetyNotificationDao.countUnreadNotifications(parent.getId());
        return ResponseEntity.ok(Map.of("success", true, "unread_count", unread, "notifications", list));
    }

    @PostMapping("/api/notifications/{id}/read")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> markNotificationRead(@PathVariable("id") int id, HttpSession session) {
        Parent parent = resolveAuthorizedParent(session);
        if (parent == null) {
            return ResponseEntity.status(401).body(Map.of("success", false, "error", "Unauthorized."));
        }
        safetyNotificationDao.markNotificationRead(id, parent.getId());
        int unread = safetyNotificationDao.countUnreadNotifications(parent.getId());
        return ResponseEntity.ok(Map.of("success", true, "unread_count", unread));
    }

    @PostMapping("/api/notifications/read-all")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> markAllNotificationsRead(HttpSession session) {
        Parent parent = resolveAuthorizedParent(session);
        if (parent == null) {
            return ResponseEntity.status(401).body(Map.of("success", false, "error", "Unauthorized."));
        }
        safetyNotificationDao.markAllNotificationsRead(parent.getId());
        return ResponseEntity.ok(Map.of("success", true, "unread_count", 0));
    }

    @PostMapping("/api/preferences")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> updatePreferences(@RequestBody Map<String, Object> payload, HttpSession session) {
        Parent parent = resolveAuthorizedParent(session);
        if (parent == null) {
            return ResponseEntity.status(401).body(Map.of("success", false, "error", "Unauthorized."));
        }
        boolean tripStarted = Boolean.TRUE.equals(payload.get("notify_trip_started"));
        boolean approaching = Boolean.TRUE.equals(payload.get("notify_approaching"));
        boolean boarding = Boolean.TRUE.equals(payload.get("notify_boarding_dropoff"));
        boolean delayGps = Boolean.TRUE.equals(payload.get("notify_delay_gps"));
        parentDao.updateNotificationPreferences(parent.getId(), tripStarted, approaching, boarding, delayGps);
        return ResponseEntity.ok(Map.of("success", true, "message", "Notification preferences saved."));
    }
}
