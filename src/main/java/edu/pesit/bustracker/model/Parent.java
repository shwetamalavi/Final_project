package edu.pesit.bustracker.model;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

public class Parent {
    private Integer id;
    private Integer userId;
    private String phone;
    private String address;
    private String approvalStatus = "APPROVED";
    private String schoolName = "PES Vidya Mandir & PU College";
    private Boolean notifyTripStarted = true;
    private Boolean notifyApproaching = true;
    private Boolean notifyBoardingDropoff = true;
    private Boolean notifyDelayGps = true;
    private LocalDateTime createdAt;

    // Joined user details
    private String username;
    private String fullName;
    private String email;
    private Boolean isActive = true;

    // Linked children mappings
    private List<ParentStudentMap> children = new ArrayList<>();

    public Parent() {}

    public Integer getId() { return id; }
    public void setId(Integer id) { this.id = id; }

    public Integer getUserId() { return userId; }
    public void setUserId(Integer userId) { this.userId = userId; }

    public String getPhone() { return phone; }
    public void setPhone(String phone) { this.phone = phone; }

    public String getAddress() { return address; }
    public void setAddress(String address) { this.address = address; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }

    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }

    public String getFullName() { return fullName; }
    public void setFullName(String fullName) { this.fullName = fullName; }

    public String getEmail() { return email; }
    public void setEmail(String email) { this.email = email; }

    public Boolean getIsActive() { return isActive; }
    public void setIsActive(Boolean isActive) { this.isActive = isActive; }

    public String getApprovalStatus() { return approvalStatus; }
    public void setApprovalStatus(String approvalStatus) { this.approvalStatus = approvalStatus; }
    public String getSchoolName() { return schoolName; }
    public void setSchoolName(String schoolName) { this.schoolName = schoolName; }
    public Boolean getNotifyTripStarted() { return notifyTripStarted; }
    public void setNotifyTripStarted(Boolean notifyTripStarted) { this.notifyTripStarted = notifyTripStarted; }
    public Boolean getNotifyApproaching() { return notifyApproaching; }
    public void setNotifyApproaching(Boolean notifyApproaching) { this.notifyApproaching = notifyApproaching; }
    public Boolean getNotifyBoardingDropoff() { return notifyBoardingDropoff; }
    public void setNotifyBoardingDropoff(Boolean notifyBoardingDropoff) { this.notifyBoardingDropoff = notifyBoardingDropoff; }
    public Boolean getNotifyDelayGps() { return notifyDelayGps; }
    public void setNotifyDelayGps(Boolean notifyDelayGps) { this.notifyDelayGps = notifyDelayGps; }

    public List<ParentStudentMap> getChildren() { return children; }
    public void setChildren(List<ParentStudentMap> children) { this.children = children; }
}
