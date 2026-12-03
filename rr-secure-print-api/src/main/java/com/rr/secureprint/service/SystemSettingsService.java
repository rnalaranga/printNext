package com.rr.secureprint.service;

import com.rr.secureprint.dto.SystemSettingsDto;
import com.rr.secureprint.entity.SystemSettingsEntity;
import com.rr.secureprint.repository.SystemSettingsRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.logging.Logger;

@Service
public class SystemSettingsService {

    private static final Logger LOGGER = Logger.getLogger(SystemSettingsService.class.getName());
    private static final Long DEFAULT_SETTINGS_ID = 1L;

    private final SystemSettingsRepository repository;
    private final AuditService auditService;

    private volatile int cachedEwbMenuTimeoutSecs = 30;
    private volatile int cachedWalkupSetupTimeoutSecs = 15;
    private volatile int cachedPostJobLockDelaySecs = 15;
    private volatile int cachedNativeSwitchPulseSecs = 1;
    private volatile double cachedPageRateLkr = 3.0;
    private volatile double cachedColorPageRateLkr = 3.0;
    private volatile boolean cacheInitialized = false;

    public SystemSettingsService(SystemSettingsRepository repository, AuditService auditService) {
        this.repository = repository;
        this.auditService = auditService;
    }

    private void syncCache(SystemSettingsEntity s) {
        if (s == null) return;
        this.cachedEwbMenuTimeoutSecs = s.getInactivityTimeoutSecs() != null ? s.getInactivityTimeoutSecs() : 30;
        this.cachedWalkupSetupTimeoutSecs = s.getWalkupSetupTimeoutSecs() != null ? s.getWalkupSetupTimeoutSecs() : 45;
        this.cachedPostJobLockDelaySecs = s.getPostJobLockDelaySecs() != null ? s.getPostJobLockDelaySecs() : 15;
        this.cachedNativeSwitchPulseSecs = s.getNativeSwitchPulseSecs() != null ? s.getNativeSwitchPulseSecs() : 1;
        this.cachedPageRateLkr = s.getPageRateLkr() != null && s.getPageRateLkr() >= 0 ? s.getPageRateLkr() : 3.0;
        this.cachedColorPageRateLkr = s.getColorPageRateLkr() != null && s.getColorPageRateLkr() >= 0 ? s.getColorPageRateLkr() : 3.0;
        this.cacheInitialized = true;
    }

    private void ensureCacheLoaded() {
        if (!cacheInitialized) {
            try {
                getOrCreateSettings();
            } catch (Exception ignored) {}
        }
    }

    public int getEwbMenuTimeoutSecs() {
        ensureCacheLoaded();
        return cachedEwbMenuTimeoutSecs;
    }

    public int getWalkupSetupTimeoutSecs() {
        ensureCacheLoaded();
        return cachedWalkupSetupTimeoutSecs;
    }

    public int getPostJobLockDelaySecs() {
        ensureCacheLoaded();
        return cachedPostJobLockDelaySecs;
    }

    public int getNativeSwitchPulseSecs() {
        ensureCacheLoaded();
        return cachedNativeSwitchPulseSecs;
    }

    public double getPageRateLkr() {
        ensureCacheLoaded();
        return cachedPageRateLkr;
    }

    public double getColorPageRateLkr() {
        ensureCacheLoaded();
        return cachedColorPageRateLkr;
    }

    /**
     * Retrieves the current system settings, ensuring default row exists.
     */
    @Transactional
    public SystemSettingsEntity getOrCreateSettings() {
        SystemSettingsEntity entity = repository.findById(DEFAULT_SETTINGS_ID).orElseGet(() -> {
            SystemSettingsEntity defaults = new SystemSettingsEntity(DEFAULT_SETTINGS_ID);
            defaults.setOrganizationName("RR Secure Print");
            defaults.setSystemTitle("nexPrint");
            defaults.setSystemSubtitle("Print Management");
            defaults.setPrimaryColor("#1D4ED8");
            defaults.setInactivityTimeoutSecs(30);
            defaults.setWalkupSetupTimeoutSecs(45);
            defaults.setPostJobLockDelaySecs(15);
            defaults.setNativeSwitchPulseSecs(1);
            defaults.setJobExpiryMinutes(60);
            defaults.setSupportContact("IT Helpdesk");
            defaults.setUpdatedAt(Instant.now());
            return repository.save(defaults);
        });
        syncCache(entity);
        return entity;
    }

    /**
     * Converts entity to DTO for API responses.
     */
    public SystemSettingsDto toDto(SystemSettingsEntity entity) {
        SystemSettingsDto dto = new SystemSettingsDto(
                entity.getOrganizationName(),
                entity.getSystemTitle(),
                entity.getSystemSubtitle(),
                entity.getLogoData(),
                entity.getLogoFilename(),
                entity.getPrimaryColor(),
                entity.getInactivityTimeoutSecs(),
                entity.getSupportContact(),
                entity.getUpdatedAt()
        );
        dto.setSmtpHost(entity.getSmtpHost());
        dto.setSmtpPort(entity.getSmtpPort());
        dto.setSmtpUsername(entity.getSmtpUsername());
        dto.setSmtpPassword(entity.getSmtpPassword());
        dto.setSmtpFromAddress(entity.getSmtpFromAddress());
        dto.setSmtpFromName(entity.getSmtpFromName());
        dto.setSmtpUseTls(entity.getSmtpUseTls());
        dto.setSmtpUseSsl(entity.getSmtpUseSsl());
        dto.setScanToEmailEnabled(entity.getScanToEmailEnabled());
        dto.setDefaultScanSubject(entity.getDefaultScanSubject());
        dto.setWalkupSetupTimeoutSecs(entity.getWalkupSetupTimeoutSecs() != null ? entity.getWalkupSetupTimeoutSecs() : 45);
        dto.setPostJobLockDelaySecs(entity.getPostJobLockDelaySecs() != null ? entity.getPostJobLockDelaySecs() : 15);
        dto.setNativeSwitchPulseSecs(entity.getNativeSwitchPulseSecs() != null ? entity.getNativeSwitchPulseSecs() : 1);
        dto.setJobExpiryMinutes(entity.getJobExpiryMinutes() != null ? entity.getJobExpiryMinutes() : 60);
        dto.setPageRateLkr(entity.getPageRateLkr() != null ? entity.getPageRateLkr() : 3.0);
        dto.setColorPageRateLkr(entity.getColorPageRateLkr() != null ? entity.getColorPageRateLkr() : 3.0);
        return dto;
    }

    /**
     * Updates general organization settings.
     */
    @Transactional
    public SystemSettingsEntity updateSettings(SystemSettingsDto dto, String adminActor, String clientIp) {
        SystemSettingsEntity settings = getOrCreateSettings();

        if (dto.getOrganizationName() != null && !dto.getOrganizationName().isBlank()) {
            settings.setOrganizationName(dto.getOrganizationName().trim());
        }
        if (dto.getSystemTitle() != null && !dto.getSystemTitle().isBlank()) {
            settings.setSystemTitle(dto.getSystemTitle().trim());
        }
        if (dto.getSystemSubtitle() != null) {
            settings.setSystemSubtitle(dto.getSystemSubtitle().trim());
        }
        if (dto.getPrimaryColor() != null && !dto.getPrimaryColor().isBlank()) {
            settings.setPrimaryColor(dto.getPrimaryColor().trim());
        }
        if (dto.getInactivityTimeoutSecs() != null && dto.getInactivityTimeoutSecs() >= 10 && dto.getInactivityTimeoutSecs() <= 3600) {
            settings.setInactivityTimeoutSecs(dto.getInactivityTimeoutSecs());
        }
        if (dto.getWalkupSetupTimeoutSecs() != null && dto.getWalkupSetupTimeoutSecs() >= 10 && dto.getWalkupSetupTimeoutSecs() <= 600) {
            settings.setWalkupSetupTimeoutSecs(dto.getWalkupSetupTimeoutSecs());
        }
        if (dto.getPostJobLockDelaySecs() != null && dto.getPostJobLockDelaySecs() >= 5 && dto.getPostJobLockDelaySecs() <= 300) {
            settings.setPostJobLockDelaySecs(dto.getPostJobLockDelaySecs());
        }
        if (dto.getNativeSwitchPulseSecs() != null && dto.getNativeSwitchPulseSecs() >= 1 && dto.getNativeSwitchPulseSecs() <= 10) {
            settings.setNativeSwitchPulseSecs(dto.getNativeSwitchPulseSecs());
        }
        if (dto.getJobExpiryMinutes() != null && dto.getJobExpiryMinutes() >= 1 && dto.getJobExpiryMinutes() <= 10080) {
            settings.setJobExpiryMinutes(dto.getJobExpiryMinutes());
        }
        if (dto.getSupportContact() != null) {
            settings.setSupportContact(dto.getSupportContact().trim());
        }

        if (dto.getSmtpHost() != null) {
            settings.setSmtpHost(dto.getSmtpHost().trim());
        }
        if (dto.getSmtpPort() != null && dto.getSmtpPort() > 0 && dto.getSmtpPort() <= 65535) {
            settings.setSmtpPort(dto.getSmtpPort());
        }
        if (dto.getSmtpUsername() != null) {
            settings.setSmtpUsername(dto.getSmtpUsername().trim());
        }
        if (dto.getSmtpPassword() != null) {
            settings.setSmtpPassword(dto.getSmtpPassword());
        }
        if (dto.getSmtpFromAddress() != null && !dto.getSmtpFromAddress().isBlank()) {
            settings.setSmtpFromAddress(dto.getSmtpFromAddress().trim());
        }
        if (dto.getSmtpFromName() != null) {
            settings.setSmtpFromName(dto.getSmtpFromName().trim());
        }
        if (dto.getSmtpUseTls() != null) {
            settings.setSmtpUseTls(dto.getSmtpUseTls());
        }
        if (dto.getSmtpUseSsl() != null) {
            settings.setSmtpUseSsl(dto.getSmtpUseSsl());
        }
        if (dto.getScanToEmailEnabled() != null) {
            settings.setScanToEmailEnabled(dto.getScanToEmailEnabled());
        }
        if (dto.getDefaultScanSubject() != null && !dto.getDefaultScanSubject().isBlank()) {
            settings.setDefaultScanSubject(dto.getDefaultScanSubject().trim());
        }
        if (dto.getPageRateLkr() != null && dto.getPageRateLkr() >= 0.0 && dto.getPageRateLkr() <= 10000.0) {
            settings.setPageRateLkr(dto.getPageRateLkr());
        }
        if (dto.getColorPageRateLkr() != null && dto.getColorPageRateLkr() >= 0.0 && dto.getColorPageRateLkr() <= 10000.0) {
            settings.setColorPageRateLkr(dto.getColorPageRateLkr());
        }

        settings.setUpdatedAt(Instant.now());
        SystemSettingsEntity saved = repository.save(settings);
        syncCache(saved);

        auditService.logEvent(
                "SYSTEM_SETTINGS_UPDATED",
                null,
                adminActor != null ? adminActor : "admin",
                null,
                null,
                clientIp,
                "Updated organization settings: " + saved.getOrganizationName() + " / " + saved.getSystemTitle(),
                "SUCCESS"
        );

        LOGGER.info("[SETTINGS] System settings updated by " + adminActor + " (" + clientIp + ")");
        return saved;
    }

    /**
     * Updates or uploads custom logo data (Base64 data URL).
     */
    @Transactional
    public SystemSettingsEntity updateLogo(String logoData, String filename, String adminActor, String clientIp) {
        if (logoData == null || logoData.isBlank()) {
            throw new IllegalArgumentException("Logo data cannot be empty.");
        }

        // Basic check for image data URL format or base64
        if (!logoData.startsWith("data:image/") && !logoData.startsWith("http")) {
            throw new IllegalArgumentException("Invalid image format. Must be a valid image Data URL.");
        }

        SystemSettingsEntity settings = getOrCreateSettings();
        settings.setLogoData(logoData);
        settings.setLogoFilename(filename != null && !filename.isBlank() ? filename : "custom-logo.png");
        settings.setUpdatedAt(Instant.now());

        SystemSettingsEntity saved = repository.save(settings);

        auditService.logEvent(
                "SYSTEM_LOGO_UPDATED",
                null,
                adminActor != null ? adminActor : "admin",
                null,
                null,
                clientIp,
                "Uploaded custom organization logo: " + settings.getLogoFilename(),
                "SUCCESS"
        );

        LOGGER.info("[SETTINGS] Custom logo updated by " + adminActor + " (" + clientIp + ")");
        return saved;
    }

    /**
     * Resets logo back to system default.
     */
    @Transactional
    public SystemSettingsEntity resetLogo(String adminActor, String clientIp) {
        SystemSettingsEntity settings = getOrCreateSettings();
        settings.setLogoData(null);
        settings.setLogoFilename(null);
        settings.setUpdatedAt(Instant.now());

        SystemSettingsEntity saved = repository.save(settings);

        auditService.logEvent(
                "SYSTEM_LOGO_RESET",
                null,
                adminActor != null ? adminActor : "admin",
                null,
                null,
                clientIp,
                "Reset organization logo to system default",
                "SUCCESS"
        );

        LOGGER.info("[SETTINGS] Organization logo reset to default by " + adminActor + " (" + clientIp + ")");
        return saved;
    }

    /**
     * Returns lightweight public branding info (for terminals, login page, and headers).
     */
    public Map<String, Object> getPublicBranding() {
        SystemSettingsEntity settings = getOrCreateSettings();
        Map<String, Object> branding = new HashMap<>();
        branding.put("organizationName", settings.getOrganizationName());
        branding.put("systemTitle", settings.getSystemTitle());
        branding.put("systemSubtitle", settings.getSystemSubtitle());
        branding.put("hasCustomLogo", settings.getLogoData() != null && !settings.getLogoData().isBlank());
        branding.put("logoData", settings.getLogoData());
        branding.put("logoFilename", settings.getLogoFilename());
        branding.put("primaryColor", settings.getPrimaryColor());
        branding.put("inactivityTimeoutSecs", settings.getInactivityTimeoutSecs() != null ? settings.getInactivityTimeoutSecs() : 30);
        branding.put("walkupSetupTimeoutSecs", settings.getWalkupSetupTimeoutSecs() != null ? settings.getWalkupSetupTimeoutSecs() : 45);
        branding.put("postJobLockDelaySecs", settings.getPostJobLockDelaySecs() != null ? settings.getPostJobLockDelaySecs() : 15);
        branding.put("nativeSwitchPulseSecs", settings.getNativeSwitchPulseSecs() != null ? settings.getNativeSwitchPulseSecs() : 1);
        branding.put("jobExpiryMinutes", settings.getJobExpiryMinutes() != null ? settings.getJobExpiryMinutes() : 60);
        branding.put("pageRateLkr", settings.getPageRateLkr() != null ? settings.getPageRateLkr() : 3.0);
        branding.put("colorPageRateLkr", settings.getColorPageRateLkr() != null ? settings.getColorPageRateLkr() : 3.0);
        branding.put("supportContact", settings.getSupportContact());
        return branding;
    }
}
