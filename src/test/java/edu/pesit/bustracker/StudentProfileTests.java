package edu.pesit.bustracker;

import edu.pesit.bustracker.dao.UserDao;
import edu.pesit.bustracker.model.Student;
import edu.pesit.bustracker.model.User;
import edu.pesit.bustracker.service.PasswordService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class StudentProfileTests {

    @Autowired private MockMvc mockMvc;
    @Autowired private UserDao userDao;
    @Autowired private PasswordService passwordService;

    private MockHttpSession registerAndCreateSession(String username, String email, String fullName, String roll, String dept, String phone) {
        Student s = userDao.registerStudent(
                username, email, passwordService.hashPassword("pass123"), fullName, roll, dept, phone);
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("user_id", s.getUserId());
        session.setAttribute("username", username);
        session.setAttribute("full_name", fullName);
        session.setAttribute("role", "student");
        return session;
    }

    @Test
    void studentDashboardRendersProfileChipDropdownAndProfilePanelWithoutRemovedItems() throws Exception {
        MockHttpSession session = registerAndCreateSession(
                "prof_stu1", "prof_stu1@pesitm.edu", "Aarav Kulkarni", "4PM24CS701", "CSE", "9876501234");

        MvcResult res = mockMvc.perform(get("/student/dashboard").session(session))
                .andExpect(status().isOk())
                .andReturn();

        String html = res.getResponse().getContentAsString();
        assertTrue(html.contains("id=\"studentProfileChipBtn\""));
        assertTrue(html.contains(">Aarav<"));
        assertTrue(html.contains(">STUDENT<"));
        assertTrue(html.contains("My profile"));
        assertTrue(html.contains("Fee payments"));
        assertTrue(html.contains("Change password"));
        assertTrue(html.contains("Log out"));

        assertTrue(html.contains("id=\"studentProfileModal\""));
        assertTrue(html.contains("Personal details"));
        assertTrue(html.contains("USN / Roll number"));
        assertTrue(html.contains("4PM24CS701"));
        assertTrue(html.contains("prof_stu1@pesitm.edu"));
        assertTrue(html.contains("9876501234"));
        assertTrue(html.contains("prof_stu1"));
        assertTrue(html.contains("My bus"));
        assertTrue(html.contains("Boarding stop"));
        assertTrue(html.contains("Fee status"));
        assertTrue(html.contains("Edit phone and email"));

        // Verify Route, Driver, and bottom Change password button are NOT inside #studentProfileModal
        int start = html.indexOf("id=\"studentProfileModal\"");
        int end = html.indexOf("id=\"studentEditContactModal\"");
        assertTrue(start > 0 && end > start);
        String profilePanelHtml = html.substring(start, end);
        assertFalse(profilePanelHtml.contains(">Route<"));
        assertFalse(profilePanelHtml.contains(">Driver<"));
        assertFalse(profilePanelHtml.contains("Change password"));
    }

    @Test
    void studentCanEditPhoneAndEmailAndChangePassword() throws Exception {
        MockHttpSession session = registerAndCreateSession(
                "prof_stu2", "prof_stu2@pesitm.edu", "Meera Nair", "4PM24CS702", "ISE", "9876505678");

        mockMvc.perform(post("/student/profile/contact")
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"9123450099\",\"email\":\"meera.updated@pesitm.edu\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.phone").value("9123450099"))
                .andExpect(jsonPath("$.email").value("meera.updated@pesitm.edu"));

        Student updated = userDao.findStudentByUserId((Integer) session.getAttribute("user_id"));
        assertNotNull(updated);
        assertEquals("9123450099", updated.getPhone());
        assertEquals("meera.updated@pesitm.edu", updated.getEmail());

        mockMvc.perform(post("/student/change-password")
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"current_password\":\"wrong\",\"new_password\":\"newpass123\",\"confirm_password\":\"newpass123\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false));

        mockMvc.perform(post("/student/change-password")
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"current_password\":\"pass123\",\"new_password\":\"newpass123\",\"confirm_password\":\"newpass123\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        User user = userDao.findById((Integer) session.getAttribute("user_id"));
        assertTrue(passwordService.matches("newpass123", user.getPasswordHash()));
    }
}
