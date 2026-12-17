package edu.pesit.bustracker.dao;

import edu.pesit.bustracker.model.Student;
import edu.pesit.bustracker.model.User;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Repository
public class UserDao {

    private final JdbcTemplate jdbcTemplate;

    public UserDao(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    private final RowMapper<User> userRowMapper = (rs, rowNum) -> {
        User user = new User();
        user.setId(rs.getInt("id"));
        user.setUsername(rs.getString("username"));
        user.setEmail(rs.getString("email"));
        user.setPasswordHash(rs.getString("password_hash"));
        user.setFullName(rs.getString("full_name"));
        user.setRole(rs.getString("role"));
        user.setIsActive(rs.getBoolean("is_active"));
        if (rs.getTimestamp("created_at") != null) {
            user.setCreatedAt(rs.getTimestamp("created_at").toLocalDateTime());
        }
        return user;
    };

    public User findByUsername(String username) {
        String sql = "SELECT * FROM users WHERE username = ?";
        try {
            return jdbcTemplate.queryForObject(sql, userRowMapper, username);
        } catch (EmptyResultDataAccessException e) {
            return null;
        }
    }

    public User findByEmail(String email) {
        String sql = "SELECT * FROM users WHERE email = ?";
        try {
            return jdbcTemplate.queryForObject(sql, userRowMapper, email);
        } catch (EmptyResultDataAccessException e) {
            return null;
        }
    }

    public User findByPhone(String phone) {
        String sql = """
            SELECT u.* FROM users u
            LEFT JOIN drivers d ON d.user_id = u.id
            LEFT JOIN students s ON s.user_id = u.id
            LEFT JOIN parents p ON p.user_id = u.id
            WHERE d.phone = ? OR s.phone = ? OR p.phone = ?
            LIMIT 1
        """;
        try {
            return jdbcTemplate.queryForObject(sql, userRowMapper, phone, phone, phone);
        } catch (EmptyResultDataAccessException e) {
            return null;
        }
    }

    /**
     * Resolves candidate accounts for login by username, email, college Library Number /
     * USN / Student ID / roll number, full name, or phone number (preserving priority order
     * so shared phone numbers can still authenticate the matching password's owner).
     */
    public List<User> findLoginCandidates(String identifier) {
        if (identifier == null || identifier.isBlank()) {
            return List.of();
        }
        String clean = identifier.trim();
        String lower = clean.toLowerCase(Locale.ROOT);
        Map<Integer, User> ordered = new LinkedHashMap<>();

        List<User> byUsername = jdbcTemplate.query(
                "SELECT * FROM users WHERE LOWER(TRIM(username)) = ?", userRowMapper, lower);
        byUsername.forEach(u -> ordered.putIfAbsent(u.getId(), u));

        List<User> byEmail = jdbcTemplate.query(
                "SELECT * FROM users WHERE LOWER(TRIM(email)) = ?", userRowMapper, lower);
        byEmail.forEach(u -> ordered.putIfAbsent(u.getId(), u));

        List<User> byOfficial = jdbcTemplate.query("""
            SELECT u.* FROM users u
            JOIN student_registrations sr ON sr.user_id = u.id
            JOIN official_college_students o ON sr.official_student_id = o.id
            WHERE LOWER(TRIM(COALESCE(o.library_number, ''))) = ?
               OR LOWER(TRIM(COALESCE(o.usn, ''))) = ?
               OR LOWER(TRIM(o.student_id)) = ?
        """, userRowMapper, lower, lower, lower);
        byOfficial.forEach(u -> ordered.putIfAbsent(u.getId(), u));

        List<User> byRoll = jdbcTemplate.query("""
            SELECT u.* FROM users u
            JOIN students s ON s.user_id = u.id
            WHERE LOWER(TRIM(COALESCE(s.roll_number, ''))) = ?
        """, userRowMapper, lower);
        byRoll.forEach(u -> ordered.putIfAbsent(u.getId(), u));

        List<User> byFullName = jdbcTemplate.query(
                "SELECT * FROM users WHERE LOWER(TRIM(full_name)) = ?", userRowMapper, lower);
        byFullName.forEach(u -> ordered.putIfAbsent(u.getId(), u));

        String digits = clean.replaceAll("[^0-9]", "");
        String phone10 = digits.length() > 10 ? digits.substring(digits.length() - 10) : digits;
        if (!digits.isEmpty()) {
            String likeSuffix = phone10.length() == 10 ? "%" + phone10 : clean;
            List<User> byPhone = jdbcTemplate.query("""
                SELECT u.* FROM users u
                LEFT JOIN drivers d ON d.user_id = u.id
                LEFT JOIN students s ON s.user_id = u.id
                LEFT JOIN parents p ON p.user_id = u.id
                WHERE d.phone = ? OR s.phone = ? OR p.phone = ?
                   OR REPLACE(REPLACE(COALESCE(d.phone, ''), '-', ''), ' ', '') LIKE ?
                   OR REPLACE(REPLACE(COALESCE(s.phone, ''), '-', ''), ' ', '') LIKE ?
                   OR REPLACE(REPLACE(COALESCE(p.phone, ''), '-', ''), ' ', '') LIKE ?
            """, userRowMapper, clean, clean, clean, likeSuffix, likeSuffix, likeSuffix);
            byPhone.forEach(u -> ordered.putIfAbsent(u.getId(), u));
        }

        return new ArrayList<>(ordered.values());
    }

    public User findById(Integer id) {
        String sql = "SELECT * FROM users WHERE id = ?";
        try {
            return jdbcTemplate.queryForObject(sql, userRowMapper, id);
        } catch (EmptyResultDataAccessException e) {
            return null;
        }
    }

    public void updatePassword(Integer userId, String newHash) {
        String sql = "UPDATE users SET password_hash = ? WHERE id = ?";
        jdbcTemplate.update(sql, newHash, userId);
    }

    public boolean existsEmailForOtherUser(String email, int excludeUserId) {
        Integer cnt = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM users WHERE LOWER(TRIM(email)) = ? AND id <> ?",
                Integer.class, email.trim().toLowerCase(Locale.ROOT), excludeUserId);
        return cnt != null && cnt > 0;
    }

    public boolean existsOfficialEmailConflictForUser(String email, int userId) {
        Integer cnt = jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM official_college_students o
            WHERE LOWER(TRIM(o.email)) = ?
              AND o.id NOT IN (SELECT sr.official_student_id FROM student_registrations sr WHERE sr.user_id = ?)
        """, Integer.class, email.trim().toLowerCase(Locale.ROOT), userId);
        return cnt != null && cnt > 0;
    }

    @Transactional
    public void updateStudentContact(int userId, String email, String phone) {
        jdbcTemplate.update("UPDATE users SET email = ? WHERE id = ?", email, userId);
        jdbcTemplate.update("UPDATE students SET phone = ? WHERE user_id = ?", phone, userId);
        jdbcTemplate.update("UPDATE student_registrations SET email = ?, phone = ? WHERE user_id = ?", email, phone, userId);
        jdbcTemplate.update("""
            UPDATE official_college_students o
            JOIN student_registrations sr ON sr.official_student_id = o.id
            SET o.email = ?, o.phone = ?
            WHERE sr.user_id = ?
        """, email, phone, userId);
    }

    @Transactional
    public Student registerStudent(String username, String email, String passwordHash, String fullName, String rollNumber, String department, String phone) {
        // 1. Insert into users table
        String userSql = "INSERT INTO users (username, email, password_hash, full_name, role) VALUES (?, ?, ?, ?, 'student')";
        KeyHolder keyHolder = new GeneratedKeyHolder();

        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(userSql, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, username);
            ps.setString(2, email);
            ps.setString(3, passwordHash);
            ps.setString(4, fullName);
            return ps;
        }, keyHolder);

        Number userIdKey = keyHolder.getKey();
        if (userIdKey == null) {
            throw new RuntimeException("Failed to generate user ID for student.");
        }
        int userId = userIdKey.intValue();

        // 2. Insert into students table
        String studentSql = "INSERT INTO students (user_id, roll_number, department, phone) VALUES (?, ?, ?, ?)";
        jdbcTemplate.update(studentSql, userId, rollNumber, department, phone);

        Student s = new Student();
        s.setUserId(userId);
        s.setUsername(username);
        s.setFullName(fullName);
        s.setEmail(email);
        s.setRollNumber(rollNumber);
        s.setDepartment(department);
        s.setPhone(phone);
        return s;
    }

    private final RowMapper<Student> studentRowMapper = (rs, rowNum) -> {
        Student s = new Student();
        s.setId(rs.getInt("id"));
        s.setUserId(rs.getInt("user_id"));
        s.setRollNumber(rs.getString("roll_number"));
        s.setDepartment(rs.getString("department"));
        s.setPhone(rs.getString("phone"));
        try {
            String cat = rs.getString("category");
            if (cat != null) s.setCategory(cat);
            s.setGradeOrClass(rs.getString("grade_or_class"));
            s.setSection(rs.getString("section"));
        } catch (Exception ignored) {}
        try {
            s.setAssignedBusId(rs.getObject("assigned_bus_id", Integer.class));
            s.setAssignedRouteId(rs.getObject("assigned_route_id", Integer.class));
            s.setPickupStopId(rs.getObject("pickup_stop_id", Integer.class));
            s.setDropStopId(rs.getObject("drop_stop_id", Integer.class));
            s.setPickupTime(rs.getString("pickup_time"));
            s.setDropTime(rs.getString("drop_time"));
            s.setSchoolName(rs.getString("school_name"));
            s.setAssignedBusNumber(rs.getString("assigned_bus_number"));
            s.setAssignedRouteName(rs.getString("assigned_route_name"));
            s.setPickupStopName(rs.getString("pickup_stop_name"));
            s.setDropStopName(rs.getString("drop_stop_name"));
        } catch (Exception ignored) {}
        if (rs.getTimestamp("created_at") != null) {
            s.setCreatedAt(rs.getTimestamp("created_at").toLocalDateTime());
        }
        s.setUsername(rs.getString("username"));
        s.setFullName(rs.getString("full_name"));
        s.setEmail(rs.getString("email"));
        s.setIsActive(rs.getBoolean("is_active"));
        return s;
    };

    public List<Student> findAllStudents() {
        String sql = """
            SELECT s.id, s.user_id, s.roll_number, s.department, s.phone, s.created_at,
                   u.username, u.full_name, u.email, u.is_active
            FROM students s
            JOIN users u ON s.user_id = u.id
            ORDER BY s.created_at DESC
        """;

        return jdbcTemplate.query(sql, studentRowMapper);
    }

    public void updateStudent(int studentId, String fullName, String email, String rollNumber, String department, String phone) {
        Integer userId = jdbcTemplate.queryForObject("SELECT user_id FROM students WHERE id = ?", Integer.class, studentId);
        if (userId != null) {
            jdbcTemplate.update("UPDATE users SET full_name = ?, email = ? WHERE id = ?", fullName, email, userId);
            jdbcTemplate.update("UPDATE students SET roll_number = ?, department = ?, phone = ? WHERE id = ?", rollNumber, department, phone, studentId);
        }
    }

    public void toggleStudentStatus(int studentId) {
        Integer userId = jdbcTemplate.queryForObject("SELECT user_id FROM students WHERE id = ?", Integer.class, studentId);
        if (userId != null) {
            jdbcTemplate.update("UPDATE users SET is_active = NOT is_active WHERE id = ?", userId);
        }
    }

    public void deleteStudent(int studentId) {
        Integer userId = jdbcTemplate.queryForObject("SELECT user_id FROM students WHERE id = ?", Integer.class, studentId);
        if (userId != null) {
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", userId);
        }
    }

    public int countStudents() {
        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM students", Integer.class);
        return count != null ? count : 0;
    }

    @Transactional
    public Student registerSchoolPuStudent(String username, String email, String passwordHash, String fullName,
                                          String rollNumber, String department, String phone,
                                          String category, String gradeOrClass, String section) {
        String userSql = "INSERT INTO users (username, email, password_hash, full_name, role) VALUES (?, ?, ?, ?, 'student')";
        KeyHolder keyHolder = new GeneratedKeyHolder();

        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(userSql, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, username);
            ps.setString(2, email);
            ps.setString(3, passwordHash);
            ps.setString(4, fullName);
            return ps;
        }, keyHolder);

        Number userIdKey = keyHolder.getKey();
        if (userIdKey == null) {
            throw new RuntimeException("Failed to generate user ID for student.");
        }
        int userId = userIdKey.intValue();

        String studentSql = "INSERT INTO students (user_id, roll_number, department, phone, category, grade_or_class, section) VALUES (?, ?, ?, ?, ?, ?, ?)";
        jdbcTemplate.update(studentSql, userId, rollNumber, department, phone,
                (category != null ? category.toLowerCase() : "school"), gradeOrClass, section);

        Student s = new Student();
        s.setUserId(userId);
        s.setUsername(username);
        s.setFullName(fullName);
        s.setEmail(email);
        s.setRollNumber(rollNumber);
        s.setDepartment(department);
        s.setPhone(phone);
        s.setCategory(category != null ? category.toLowerCase() : "school");
        s.setGradeOrClass(gradeOrClass);
        s.setSection(section);
        return s;
    }

    public List<Student> findStudentsForSchoolAndPu() {
        String sql = """
            SELECT s.id, s.user_id, s.roll_number, s.department, s.phone, s.created_at,
                   s.category, s.grade_or_class, s.section, s.school_name,
                   COALESCE(r.assigned_bus_id, s.assigned_bus_id) AS assigned_bus_id,
                   s.assigned_route_id, s.pickup_stop_id, s.drop_stop_id, s.pickup_time, s.drop_time,
                   b.bus_number AS assigned_bus_number,
                   r.route_name AS assigned_route_name,
                   ps.stop_name AS pickup_stop_name,
                   ds.stop_name AS drop_stop_name,
                   u.username, u.full_name, u.email, u.is_active
            FROM students s
            JOIN users u ON s.user_id = u.id
            LEFT JOIN routes r ON s.assigned_route_id = r.id
            LEFT JOIN buses b ON COALESCE(r.assigned_bus_id, s.assigned_bus_id) = b.id
            LEFT JOIN bus_stops ps ON s.pickup_stop_id = ps.id
            LEFT JOIN bus_stops ds ON s.drop_stop_id = ds.id
            WHERE s.category IN ('school', 'pu')
            ORDER BY s.created_at DESC
        """;
        return jdbcTemplate.query(sql, studentRowMapper);
    }

    public Student findStudentById(int studentId) {
        String sql = """
            SELECT s.id, s.user_id, s.roll_number, s.department, s.phone, s.created_at,
                   s.category, s.grade_or_class, s.section, s.school_name,
                   COALESCE(r.assigned_bus_id, s.assigned_bus_id) AS assigned_bus_id,
                   s.assigned_route_id, s.pickup_stop_id, s.drop_stop_id, s.pickup_time, s.drop_time,
                   b.bus_number AS assigned_bus_number,
                   r.route_name AS assigned_route_name,
                   ps.stop_name AS pickup_stop_name,
                   ds.stop_name AS drop_stop_name,
                   u.username, u.full_name, u.email, u.is_active
            FROM students s
            JOIN users u ON s.user_id = u.id
            LEFT JOIN routes r ON s.assigned_route_id = r.id
            LEFT JOIN buses b ON COALESCE(r.assigned_bus_id, s.assigned_bus_id) = b.id
            LEFT JOIN bus_stops ps ON s.pickup_stop_id = ps.id
            LEFT JOIN bus_stops ds ON s.drop_stop_id = ds.id
            WHERE s.id = ?
        """;
        try {
            return jdbcTemplate.queryForObject(sql, studentRowMapper, studentId);
        } catch (EmptyResultDataAccessException e) {
            return null;
        }
    }

    public Student findStudentByUserId(int userId) {
        String sql = """
            SELECT s.id, s.user_id, s.roll_number, s.department, s.phone, s.created_at,
                   s.category, s.grade_or_class, s.section, s.school_name,
                   COALESCE(r.assigned_bus_id, s.assigned_bus_id) AS assigned_bus_id,
                   s.assigned_route_id, s.pickup_stop_id, s.drop_stop_id, s.pickup_time, s.drop_time,
                   b.bus_number AS assigned_bus_number,
                   r.route_name AS assigned_route_name,
                   ps.stop_name AS pickup_stop_name,
                   ds.stop_name AS drop_stop_name,
                   u.username, u.full_name, u.email, u.is_active
            FROM students s
            JOIN users u ON s.user_id = u.id
            LEFT JOIN routes r ON s.assigned_route_id = r.id
            LEFT JOIN buses b ON COALESCE(r.assigned_bus_id, s.assigned_bus_id) = b.id
            LEFT JOIN bus_stops ps ON s.pickup_stop_id = ps.id
            LEFT JOIN bus_stops ds ON s.drop_stop_id = ds.id
            WHERE s.user_id = ?
        """;
        try {
            return jdbcTemplate.queryForObject(sql, studentRowMapper, userId);
        } catch (EmptyResultDataAccessException e) {
            return null;
        }
    }

    @Transactional
    public void updateStudentTransitAssignment(int studentId, Integer busId, Integer routeId,
                                               Integer pickupStopId, Integer dropStopId,
                                               String pickupTime, String dropTime) {
        jdbcTemplate.update("""
            UPDATE students
            SET assigned_bus_id = ?, assigned_route_id = ?,
                pickup_stop_id = ?, drop_stop_id = ?,
                pickup_time = ?, drop_time = ?
            WHERE id = ?
        """, busId, routeId, pickupStopId, dropStopId, pickupTime, dropTime, studentId);

        jdbcTemplate.update("""
            UPDATE parent_student_map
            SET assigned_bus_id = COALESCE(?, assigned_bus_id),
                assigned_route_id = COALESCE(?, assigned_route_id),
                pickup_stop_id = ?,
                drop_stop_id = ?,
                pickup_time = ?,
                drop_time = ?
            WHERE student_id = ?
        """, busId, routeId, pickupStopId, dropStopId, pickupTime, dropTime, studentId);
    }

    public void updateSchoolPuStudent(int studentId, String fullName, String email, String rollNumber,
                                      String department, String phone, String category, String gradeOrClass, String section) {
        updateSchoolPuStudent(studentId, fullName, email, rollNumber, department, phone, category, gradeOrClass, section, null);
    }

    public void updateSchoolPuStudent(int studentId, String fullName, String email, String rollNumber,
                                      String department, String phone, String category, String gradeOrClass, String section,
                                      String schoolName) {
        Integer userId = jdbcTemplate.queryForObject("SELECT user_id FROM students WHERE id = ?", Integer.class, studentId);
        if (userId != null) {
            jdbcTemplate.update("UPDATE users SET full_name = ?, email = ? WHERE id = ?", fullName, email, userId);
            String cleanSchool = (schoolName != null && !schoolName.isBlank()) ? schoolName.trim() : null;
            jdbcTemplate.update("UPDATE students SET roll_number = ?, department = ?, phone = ?, category = ?, grade_or_class = ?, section = ?, school_name = COALESCE(?, school_name) WHERE id = ?",
                    rollNumber, department, phone, (category != null ? category.toLowerCase() : "school"), gradeOrClass, section, cleanSchool, studentId);
        }
    }

    public int countSchoolAndPuStudents() {
        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM students WHERE category IN ('school', 'pu')", Integer.class);
        return count != null ? count : 0;
    }
}
