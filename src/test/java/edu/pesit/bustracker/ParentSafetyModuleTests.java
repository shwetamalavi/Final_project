package edu.pesit.bustracker;

import edu.pesit.bustracker.controller.DriverController;
import edu.pesit.bustracker.controller.SchoolPuParentController;
import edu.pesit.bustracker.dao.*;
import edu.pesit.bustracker.model.*;
import edu.pesit.bustracker.service.PasswordService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.ui.ExtendedModelMap;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class ParentSafetyModuleTests {

    @Autowired private SchoolPuParentController parentController;
    @Autowired private DriverController driverController;
    @Autowired private ParentDao parentDao;
    @Autowired private UserDao userDao;
    @Autowired private DriverDao driverDao;
    @Autowired private BusDao busDao;
    @Autowired private RouteDao routeDao;
    @Autowired private TripDao tripDao;
    @Autowired private LocationDao locationDao;
    @Autowired private SafetyNotificationDao safetyNotificationDao;
    @Autowired private PasswordService passwordService;
    @Autowired private JdbcTemplate jdbcTemplate;

    private MockHttpSession parentSession(Parent p) {
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("user_id", p.getUserId());
        s.setAttribute("username", p.getUsername());
        s.setAttribute("full_name", p.getFullName());
        s.setAttribute("role", "parent");
        s.setAttribute("parent_id", p.getId());
        return s;
    }

    private MockHttpSession driverSession(Driver d) {
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("user_id", d.getUserId());
        s.setAttribute("username", d.getUsername());
        s.setAttribute("full_name", d.getFullName());
        s.setAttribute("role", "driver");
        s.setAttribute("driver_id", d.getId());
        return s;
    }

    @Test
    void unauthenticatedAndSuspendedParentsAreBlocked() {
        String view = parentController.dashboard(null, new MockHttpSession(), new ExtendedModelMap(), new RedirectAttributesModelMap());
        assertEquals("redirect:/school-pu/login?role=parent", view);

        ResponseEntity<Map<String, Object>> apiUnauth = parentController.apiDashboard(null, new MockHttpSession());
        assertEquals(401, apiUnauth.getStatusCode().value());

        Parent suspended = parentDao.createParent(
                "susp_par", "susppar@transitx.local", passwordService.hashPassword("pass123"),
                "Suspended Parent", "9888001122", "Shimoga");
        parentDao.updateApprovalStatus(suspended.getId(), "SUSPENDED");

        ResponseEntity<Map<String, Object>> apiSusp = parentController.apiChildren(parentSession(suspended));
        assertEquals(401, apiSusp.getStatusCode().value());
    }

    @Test
    void strictParentOwnershipBlocksCrossChildAccessAndSupportsMultiChild() {
        Route r101 = routeDao.findById(101);
        assertNotNull(r101);
        List<BusStop> stops = r101.getStops();
        Integer pStopId = stops.isEmpty() ? null : stops.get(0).getId();
        Integer dStopId = stops.size() > 1 ? stops.get(stops.size() - 1).getId() : pStopId;

        userDao.registerSchoolPuStudent("kidA_u", "kida@t.local", "h", "Kid Alpha", "SCH-KA1", "School", "9000111222", "school", "3rd", "A");
        Integer kidAId = jdbcTemplate.queryForObject("SELECT id FROM students WHERE roll_number = 'SCH-KA1'", Integer.class);
        userDao.registerSchoolPuStudent("kidB_u", "kidb@t.local", "h", "Kid Beta", "SCH-KB2", "School", "9000111223", "school", "5th", "B");
        Integer kidBId = jdbcTemplate.queryForObject("SELECT id FROM students WHERE roll_number = 'SCH-KB2'", Integer.class);
        userDao.registerSchoolPuStudent("kidC_u", "kidc@t.local", "h", "Kid Gamma", "SCH-KC3", "School", "9000111224", "school", "7th", "C");
        Integer kidCId = jdbcTemplate.queryForObject("SELECT id FROM students WHERE roll_number = 'SCH-KC3'", Integer.class);

        userDao.updateStudentTransitAssignment(kidAId, r101.getAssignedBusId(), 101, pStopId, dStopId, "07:45 AM", "04:00 PM");
        userDao.updateStudentTransitAssignment(kidBId, r101.getAssignedBusId(), 101, pStopId, dStopId, "07:45 AM", "04:00 PM");
        userDao.updateStudentTransitAssignment(kidCId, r101.getAssignedBusId(), 101, pStopId, dStopId, "07:45 AM", "04:00 PM");

        Parent parA = parentDao.createParent("par_alpha", "pa@t.local", "h", "Parent Alpha", "9111111111", "Addr A");
        Parent parB = parentDao.createParent("par_beta", "pb@t.local", "h", "Parent Beta", "9222222222", "Addr B");

        parentDao.linkChildToParent(parA.getId(), kidAId, "Mother", r101.getAssignedBusId(), 101, pStopId, dStopId, "07:45 AM", "04:00 PM");
        parentDao.linkChildToParent(parA.getId(), kidBId, "Mother", r101.getAssignedBusId(), 101, pStopId, dStopId, "07:45 AM", "04:00 PM");
        parentDao.linkChildToParent(parB.getId(), kidCId, "Father", r101.getAssignedBusId(), 101, pStopId, dStopId, "07:45 AM", "04:00 PM");

        Parent loadedB = parentDao.findById(parB.getId());
        Integer mapIdBelongingToB = loadedB.getChildren().get(0).getId();

        // Multi-child check for Parent A
        ResponseEntity<Map<String, Object>> childrenA = parentController.apiChildren(parentSession(parA));
        assertEquals(200, childrenA.getStatusCode().value());
        @SuppressWarnings("unchecked")
        List<ParentStudentMap> listA = (List<ParentStudentMap>) childrenA.getBody().get("children");
        assertEquals(2, listA.size());

        // Cross-parent access must return 403
        ResponseEntity<Map<String, Object>> forbiddenTrack = parentController.trackChildBus(mapIdBelongingToB, parentSession(parA));
        assertEquals(403, forbiddenTrack.getStatusCode().value());
        ResponseEntity<Map<String, Object>> forbiddenHistory = parentController.safetyHistory(mapIdBelongingToB, parentSession(parA));
        assertEquals(403, forbiddenHistory.getStatusCode().value());
    }

    @Test
    void boardingAndDropOffSafetyEventsNotificationsAndGpsFreshnessWorkEndToEnd() {
        Route r101 = routeDao.findById(101);
        assertNotNull(r101);
        Integer busId = r101.getAssignedBusId();
        Integer driverId = r101.getAssignedDriverId();
        assertNotNull(busId);
        assertNotNull(driverId);

        Driver assignedDriver = driverDao.findById(driverId);
        Driver otherDriver = driverDao.findDriversForSchoolAndPu().stream()
                .filter(d -> !d.getId().equals(driverId))
                .findFirst()
                .orElse(null);

        List<BusStop> stops = r101.getStops();
        Integer pickupStopId = stops.isEmpty() ? null : stops.get(0).getId();
        Integer dropStopId = stops.size() > 1 ? stops.get(stops.size() - 1).getId() : pickupStopId;

        userDao.registerSchoolPuStudent("safe_stu", "safestu@t.local", "h", "Rohan Rao", "SCH-SAFE-1", "School", "9333344444", "school", "4th", "A");
        Integer stuId = jdbcTemplate.queryForObject("SELECT id FROM students WHERE roll_number = 'SCH-SAFE-1'", Integer.class);
        userDao.updateStudentTransitAssignment(stuId, busId, 101, pickupStopId, dropStopId, "07:45 AM", "04:00 PM");

        // Unassigned college student must be rejected by driver safety confirmation
        userDao.registerSchoolPuStudent("other_stu", "otherstu@t.local", "h", "Other Kid", "COL-OTH-1", "CS", "9333344455", "college", null, null);
        Integer otherStuId = jdbcTemplate.queryForObject("SELECT id FROM students WHERE roll_number = 'COL-OTH-1'", Integer.class);

        Parent par = parentDao.createParent("par_rohan", "pr@t.local", "h", "Mrs. Rao", "9444455555", "Gopala");
        parentDao.linkChildToParent(par.getId(), stuId, "Mother", busId, 101, pickupStopId, dropStopId, "07:45 AM", "04:00 PM");
        Integer mapId = parentDao.findById(par.getId()).getChildren().get(0).getId();

        Trip existingTrip = tripDao.findActiveTripByBus(busId);
        if (existingTrip != null) {
            tripDao.endTrip(existingTrip.getId());
        }
        Trip trip = tripDao.startTrip(driverId, busId, 101, "Safety E2E test", "sess-safety");
        int tripId = trip.getId();

        // 1. Unauthorized/other driver cannot confirm boarding
        if (otherDriver != null) {
            ResponseEntity<Map<String, Object>> otherRes = driverController.confirmSafetyEvent(
                    tripId, Map.of("student_id", stuId, "event_type", "BOARDED"), driverSession(otherDriver));
            assertEquals(403, otherRes.getStatusCode().value());
        }

        // 2. Student not on this route rejected
        ResponseEntity<Map<String, Object>> wrongStu = driverController.confirmSafetyEvent(
                tripId, Map.of("student_id", otherStuId, "event_type", "BOARDED"), driverSession(assignedDriver));
        assertEquals(403, wrongStu.getStatusCode().value());

        // 3. Cannot confirm drop-off before boarding
        ResponseEntity<Map<String, Object>> prematureDrop = driverController.confirmSafetyEvent(
                tripId, Map.of("student_id", stuId, "event_type", "DROPPED_OFF"), driverSession(assignedDriver));
        assertEquals(400, prematureDrop.getStatusCode().value(), "Body: " + prematureDrop.getBody());

        // 4. Confirm Boarding -> returns 200, updates parent status + creates notification
        ResponseEntity<Map<String, Object>> boardOk = driverController.confirmSafetyEvent(
                tripId, Map.of("student_id", stuId, "event_type", "BOARDED", "latitude", 13.93, "longitude", 75.56),
                driverSession(assignedDriver));
        assertEquals(200, boardOk.getStatusCode().value());

        // 5. Duplicate Boarding blocked (409)
        ResponseEntity<Map<String, Object>> dupBoard = driverController.confirmSafetyEvent(
                tripId, Map.of("student_id", stuId, "event_type", "BOARDED"), driverSession(assignedDriver));
        assertEquals(409, dupBoard.getStatusCode().value());

        // 6. Confirm Drop-off -> returns 200, updates parent status + safety history + creates notification
        ResponseEntity<Map<String, Object>> dropOk = driverController.confirmSafetyEvent(
                tripId, Map.of("student_id", stuId, "event_type", "DROPPED_OFF"), driverSession(assignedDriver));
        assertEquals(200, dropOk.getStatusCode().value());

        // 7. Duplicate Drop-off blocked (409)
        ResponseEntity<Map<String, Object>> dupDrop = driverController.confirmSafetyEvent(
                tripId, Map.of("student_id", stuId, "event_type", "DROPPED_OFF"), driverSession(assignedDriver));
        assertEquals(409, dupDrop.getStatusCode().value());

        // 8. Check fresh vs stale GPS in Parent tracking
        long freshMs = System.currentTimeMillis();
        locationDao.recordLocation(tripId, busId, BigDecimal.valueOf(13.9305), BigDecimal.valueOf(75.5675),
                BigDecimal.valueOf(8.0), BigDecimal.valueOf(24.0), BigDecimal.valueOf(90.0), freshMs);

        ResponseEntity<Map<String, Object>> trackFresh = parentController.trackChildBus(mapId, parentSession(par));
        assertEquals(200, trackFresh.getStatusCode().value());
        assertEquals("MOVING", trackFresh.getBody().get("trip_motion_status"));
        assertEquals(Boolean.TRUE, trackFresh.getBody().get("has_location"));
        @SuppressWarnings("unchecked")
        Map<String, Object> safety = (Map<String, Object>) trackFresh.getBody().get("safety");
        assertEquals("DROPPED_OFF", safety.get("status"));

        // Make GPS older than 60s -> must NOT show outdated GPS as live!
        jdbcTemplate.update("UPDATE bus_locations SET fix_timestamp_ms = ? WHERE trip_id = ?",
                freshMs - 120_000L, tripId);
        ResponseEntity<Map<String, Object>> trackStale = parentController.trackChildBus(mapId, parentSession(par));
        assertEquals("GPS_UNAVAILABLE", trackStale.getBody().get("trip_motion_status"));
        assertEquals(Boolean.FALSE, trackStale.getBody().get("has_location"));
        assertEquals(Boolean.TRUE, trackStale.getBody().get("is_stale"));

        // Verify Safety Event History & Notifications + Mark All Read
        ResponseEntity<Map<String, Object>> histRes = parentController.safetyHistory(mapId, parentSession(par));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> historyRows = (List<Map<String, Object>>) histRes.getBody().get("history");
        assertFalse(historyRows.isEmpty());
        assertEquals("DROPPED_OFF", historyRows.get(0).get("confirmation_status"));

        ResponseEntity<Map<String, Object>> notifRes = parentController.getNotifications(parentSession(par));
        assertTrue(((Integer) notifRes.getBody().get("unread_count")) >= 2);
        parentController.markAllNotificationsRead(parentSession(par));
        ResponseEntity<Map<String, Object>> afterRead = parentController.getNotifications(parentSession(par));
        assertEquals(0, afterRead.getBody().get("unread_count"));
    }
}
