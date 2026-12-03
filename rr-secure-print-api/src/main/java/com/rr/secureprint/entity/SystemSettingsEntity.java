package com.rr.secureprint.entity;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "system_settings")
public class SystemSettingsEntity {

    @Id
    private Long id = 1L;

    @Column(name = "organization_name", length = 255)
    private String organizationName = "RR Secure Print";

    @Column(name = "system_title", length = 128)
    private String systemTitle = "nexPrint";

    @Column(name = "system_subtitle", length = 255)
    private String systemSubtitle = "Print Management";

    @Column(name = "logo_data", columnDefinition = "TEXT")
    private String logoData;

    @Column(name = "logo_filename", length = 255)
    private String logoFilename;

    @Column(name = "primary_color", length = 32)
    private String primaryColor = "#1D4ED8";

    @Column(name = "inactivity_timeout_secs")
    private Integer inactivityTimeoutSecs = 60;

    @Column(name = "walkup_setup_timeout_secs")
    private Integer walkupSetupTimeoutSecs = 15;

    @Column(name = "post_job_lock_delay_secs")
    private Integer postJobLockDelaySecs = 15;

    @Column(name = "native_switch_pulse_secs")
    private Integer nativeSwitchPulseSecs = 1;

    @Column(name = "job_expiry_minutes")
    private Integer jobExpiryMinutes = 60;

    @Column(name = "support_contact", length = 255)
    private String supportContact = "IT Helpdesk";

    @Column(name = "smtp_host", length = 255)
    private String smtpHost;

    @Column(name = "smtp_port")
    private Integer smtpPort = 587;

    @Column(name = "smtp_username", length = 128)
    private String smtpUsername;

    @Column(name = "smtp_password", length = 255)
    private String smtpPassword;

    @Column(name = "smtp_from_address", length = 255)
    private String smtpFromAddress = "scan@rrconstruction.lk";

    @Column(name = "smtp_from_name", length = 128)
    private String smtpFromName = "RR MFP Scanner";

    @Column(name = "smtp_use_tls")
    private Boolean smtpUseTls = true;

    @Column(name = "smtp_use_ssl")
    private Boolean smtpUseSsl = false;

    @Column(name = "scan_to_email_enabled")
    private Boolean scanToEmailEnabled = true;

    @Column(name = "default_scan_subject", length = 255)
    private String defaultScanSubject = "Scanned Document from {printer}";

    @Column(name = "page_rate_lkr")
    private Double pageRateLkr = 3.0;

    @Column(name = "color_page_rate_lkr")
    private Double colorPageRateLkr = 3.0;

    @Column(name = "updated_at")
    private Instant updatedAt = Instant.now();

    public SystemSettingsEntity() {
    }

    public SystemSettingsEntity(Long id) {
        this.id = id;
    }

    // Getters and Setters

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getOrganizationName() {
        return organizationName;
    }

    public void setOrganizationName(String organizationName) {
        this.organizationName = organizationName;
    }

    public String getSystemTitle() {
        return systemTitle;
    }

    public void setSystemTitle(String systemTitle) {
        this.systemTitle = systemTitle;
    }

    public String getSystemSubtitle() {
        return systemSubtitle;
    }

    public void setSystemSubtitle(String systemSubtitle) {
        this.systemSubtitle = systemSubtitle;
    }

    public String getLogoData() {
        return logoData;
    }

    public void setLogoData(String logoData) {
        this.logoData = logoData;
    }

    public String getLogoFilename() {
        return logoFilename;
    }

    public void setLogoFilename(String logoFilename) {
        this.logoFilename = logoFilename;
    }

    public String getPrimaryColor() {
        return primaryColor;
    }

    public void setPrimaryColor(String primaryColor) {
        this.primaryColor = primaryColor;
    }

    public Integer getInactivityTimeoutSecs() {
        return inactivityTimeoutSecs;
    }

    public void setInactivityTimeoutSecs(Integer inactivityTimeoutSecs) {
        this.inactivityTimeoutSecs = inactivityTimeoutSecs;
    }

    public Integer getWalkupSetupTimeoutSecs() {
        return walkupSetupTimeoutSecs;
    }

    public void setWalkupSetupTimeoutSecs(Integer walkupSetupTimeoutSecs) {
        this.walkupSetupTimeoutSecs = walkupSetupTimeoutSecs;
    }

    public Integer getPostJobLockDelaySecs() {
        return postJobLockDelaySecs;
    }

    public void setPostJobLockDelaySecs(Integer postJobLockDelaySecs) {
        this.postJobLockDelaySecs = postJobLockDelaySecs;
    }

    public Integer getNativeSwitchPulseSecs() {
        return nativeSwitchPulseSecs;
    }

    public void setNativeSwitchPulseSecs(Integer nativeSwitchPulseSecs) {
        this.nativeSwitchPulseSecs = nativeSwitchPulseSecs;
    }

    public Integer getJobExpiryMinutes() {
        return jobExpiryMinutes;
    }

    public void setJobExpiryMinutes(Integer jobExpiryMinutes) {
        this.jobExpiryMinutes = jobExpiryMinutes;
    }

    public String getSupportContact() {
        return supportContact;
    }

    public void setSupportContact(String supportContact) {
        this.supportContact = supportContact;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }

    public String getSmtpHost() { return smtpHost; }
    public void setSmtpHost(String smtpHost) { this.smtpHost = smtpHost; }

    public Integer getSmtpPort() { return smtpPort; }
    public void setSmtpPort(Integer smtpPort) { this.smtpPort = smtpPort; }

    public String getSmtpUsername() { return smtpUsername; }
    public void setSmtpUsername(String smtpUsername) { this.smtpUsername = smtpUsername; }

    public String getSmtpPassword() { return smtpPassword; }
    public void setSmtpPassword(String smtpPassword) { this.smtpPassword = smtpPassword; }

    public String getSmtpFromAddress() { return smtpFromAddress; }
    public void setSmtpFromAddress(String smtpFromAddress) { this.smtpFromAddress = smtpFromAddress; }

    public String getSmtpFromName() { return smtpFromName; }
    public void setSmtpFromName(String smtpFromName) { this.smtpFromName = smtpFromName; }

    public Boolean getSmtpUseTls() { return smtpUseTls; }
    public void setSmtpUseTls(Boolean smtpUseTls) { this.smtpUseTls = smtpUseTls; }

    public Boolean getSmtpUseSsl() { return smtpUseSsl; }
    public void setSmtpUseSsl(Boolean smtpUseSsl) { this.smtpUseSsl = smtpUseSsl; }

    public Boolean getScanToEmailEnabled() { return scanToEmailEnabled; }
    public void setScanToEmailEnabled(Boolean scanToEmailEnabled) { this.scanToEmailEnabled = scanToEmailEnabled; }

    public String getDefaultScanSubject() { return defaultScanSubject; }
    public void setDefaultScanSubject(String defaultScanSubject) { this.defaultScanSubject = defaultScanSubject; }

    public Double getPageRateLkr() { return pageRateLkr; }
    public void setPageRateLkr(Double pageRateLkr) { this.pageRateLkr = pageRateLkr; }

    public Double getColorPageRateLkr() { return colorPageRateLkr; }
    public void setColorPageRateLkr(Double colorPageRateLkr) { this.colorPageRateLkr = colorPageRateLkr; }
}
