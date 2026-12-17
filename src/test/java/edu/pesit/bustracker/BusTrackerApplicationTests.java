package edu.pesit.bustracker;

import edu.pesit.bustracker.controller.AuthController;
import edu.pesit.bustracker.dao.BusDao;
import edu.pesit.bustracker.dao.CollegeStudentDao;
import edu.pesit.bustracker.dao.RouteDao;
import edu.pesit.bustracker.dao.UserDao;
import edu.pesit.bustracker.model.Bus;
import edu.pesit.bustracker.model.OfficialCollegeStudent;
import edu.pesit.bustracker.model.Route;
import edu.pesit.bustracker.model.User;
import edu.pesit.bustracker.service.CollegeStudentService;
import edu.pesit.bustracker.service.HaversineService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class BusTrackerApplicationTests {

    @Autowired
    private HaversineService haversineService;

    @Autowired
    private BusDao busDao;

    @Autowired
    private RouteDao routeDao;

    @Autowired
    private UserDao userDao;

    @Autowired
    private CollegeStudentDao collegeStudentDao;

    @Autowired
    private CollegeStudentService collegeStudentService;

    @Autowired
    private AuthController authController;

    @Test
    void contextLoads() {
        assertNotNull(haversineService);
        assertNotNull(busDao);
        assertNotNull(routeDao);
        assertNotNull(userDao);
    }

    @Test
    void testHaversineDistanceAndEta() {
        // Shivamogga KSRTC Stand Coordinates to PESITM Campus Coordinates
        double ksrtcStandLat = 13.92899;
        double ksrtcStandLon = 75.56806;
        double pesitmLat = 13.96150;
        double pesitmLon = 75.50820;

        double distance = haversineService.calculateDistance(ksrtcStandLat, ksrtcStandLon, pesitmLat, pesitmLon);
        assertTrue(distance > 5.0 && distance < 15.0, "Calculated distance should be realistic (~7-10 km)");

        Map<String, Object> etaResult = haversineService.calculateEta(distance, 30.0);
        assertNotNull(etaResult.get("minutes"));
        assertTrue((int) etaResult.get("minutes") > 0);
    }

    @Test
    void testDatabaseFleetQueries() {
        List<Bus> buses = busDao.findAllBuses(null);
        assertNotNull(buses);
        assertFalse(buses.isEmpty(), "Fleet should contain seeded buses");

        List<Route> routes = routeDao.findAllRoutes();
        assertNotNull(routes);
        assertFalse(routes.isEmpty(), "Routes should be present");

        User admin = userDao.findByUsername("admin");
        assertNotNull(admin, "Admin account must exist");
        assertEquals("admin", admin.getRole());
    }

    @Test
    @Transactional
    @SuppressWarnings("unchecked")
    void testBarcodeLookupCleansControlCharsPopulatesDetailsAndBlocksDuplicates() {
        assertEquals("LIB-SCAN-01", CollegeStudentService.cleanScannedCode("  \tLIB-SCAN-01\r\n "));

        OfficialCollegeStudent created = collegeStudentDao.createOfficialStudent(
                "Barcode Test Student", null, "LIB-SCAN-01", "CSE", "2nd Year",
                "barcodetest01@pesitm.edu", "9876500111", "Alkola Circle", null);
        assertNotNull(created);

        // Unknown barcode -> "Student not found"
        ResponseEntity<Map<String, Object>> miss = authController.lookupStudentByBarcode("UNKNOWN-BARCODE-99");
        assertEquals(200, miss.getStatusCode().value());
        assertEquals(Boolean.FALSE, miss.getBody().get("found"));
        assertEquals("Student not found", miss.getBody().get("error"));

        // Matching barcode with spaces & control characters -> returns official record details
        ResponseEntity<Map<String, Object>> hit = authController.lookupStudentByBarcode(" \tLIB-SCAN-01\r\n ");
        assertEquals(200, hit.getStatusCode().value());
        assertEquals(Boolean.TRUE, hit.getBody().get("found"));
        assertEquals(Boolean.FALSE, hit.getBody().get("already_registered"));
        assertEquals("LIB-SCAN-01", hit.getBody().get("raw_value"));
        Map<String, Object> stu = (Map<String, Object>) hit.getBody().get("student");
        assertEquals("Barcode Test Student", stu.get("full_name"));
        assertEquals("barcodetest01@pesitm.edu", stu.get("email"));

        // Register once cleanly
        Map<String, Object> regRes = collegeStudentService.registerVerifiedStudent(
                "LIB-SCAN-01", "Barcode Test Student", "CSE", "2nd Year",
                "barcodetest01@pesitm.edu", "9876500111", null, null, "pass123", "pass123");
        assertEquals(Boolean.TRUE, regRes.get("success"));

        // Subsequent scan of same ID must block duplicates
        ResponseEntity<Map<String, Object>> dup = authController.lookupStudentByBarcode("LIB-SCAN-01");
        assertEquals(Boolean.TRUE, dup.getBody().get("already_registered"));
        assertEquals(Boolean.FALSE, dup.getBody().get("success"));

        // Username derived from Library Number cleanly
        assertEquals("lib-scan-01", regRes.get("username"));

        // Verify newly registered student can sign in using Library Number, Full Name, or Email
        assertEquals("redirect:/student/dashboard", authController.handleLogin(
                "LIB-SCAN-01", "pass123", "student", new MockHttpSession(), new RedirectAttributesModelMap()));
        assertEquals("redirect:/student/dashboard", authController.handleLogin(
                "Barcode Test Student", "pass123", "student", new MockHttpSession(), new RedirectAttributesModelMap()));
        assertEquals("redirect:/student/dashboard", authController.handleLogin(
                "BARCODETEST01@PESITM.EDU", "pass123", "student", new MockHttpSession(), new RedirectAttributesModelMap()));

        // Verify second student sharing the same phone number can also sign in via phone & Library No
        OfficialCollegeStudent second = collegeStudentDao.createOfficialStudent(
                "Sibling Test Student", null, "LIB-SCAN-02", "CSE", "1st Year",
                "barcodetest02@pesitm.edu", "9876500111", "Alkola Circle", null);
        assertNotNull(second);
        Map<String, Object> regRes2 = collegeStudentService.registerVerifiedStudent(
                "LIB-SCAN-02", "Sibling Test Student", "CSE", "1st Year",
                "barcodetest02@pesitm.edu", "9876500111", null, null, "pass999", "pass999");
        assertEquals(Boolean.TRUE, regRes2.get("success"));
        assertEquals("redirect:/student/dashboard", authController.handleLogin(
                "9876500111", "pass999", "student", new MockHttpSession(), new RedirectAttributesModelMap()));
        assertEquals("redirect:/student/dashboard", authController.handleLogin(
                "LIB-SCAN-02", "pass999", "student", new MockHttpSession(), new RedirectAttributesModelMap()));
    }
}
