package com.rr.secureprint.service;

import com.rr.secureprint.dto.FleetMonitoringSummaryDto;
import com.rr.secureprint.dto.PrinterMonitoringDto;
import com.rr.secureprint.entity.SystemSettingsEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Monitors fleet hardware state and notifies IT/Admin via Audit Log and optional SMTP email
 * when a printer goes OFFLINE, enters ERROR (Paper Empty / Jam / Waste Full), or Toner <= 10%.
 */
@Service
public class AlertNotificationService {

    private static final Logger log = LoggerFactory.getLogger(AlertNotificationService.class);
    private static final long COOLDOWN_MS = 4 * 60 * 60 * 1000L; // 4 hours per alert key
    private static final Pattern EMAIL_PATTERN = Pattern.compile("[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}");

    private final SnmpMonitoringService snmpMonitoringService;
    private final SystemSettingsService systemSettingsService;
    private final SmtpEmailService smtpEmailService;
    private final AuditService auditService;
    private final Map<String, Long> lastAlertSentMs = new ConcurrentHashMap<>();

    public AlertNotificationService(SnmpMonitoringService snmpMonitoringService,
                                    SystemSettingsService systemSettingsService,
                                    SmtpEmailService smtpEmailService,
                                    AuditService auditService) {
        this.snmpMonitoringService = snmpMonitoringService;
        this.systemSettingsService = systemSettingsService;
        this.smtpEmailService = smtpEmailService;
        this.auditService = auditService;
    }

    @Scheduled(fixedDelay = 120000, initialDelay = 60000)
    public void checkFleetAlerts() {
        try {
            FleetMonitoringSummaryDto fleet = snmpMonitoringService.getFleetMonitoring(false, 0);
            if (fleet == null || fleet.getPrinters() == null) return;

            for (PrinterMonitoringDto p : fleet.getPrinters()) {
                String status = p.getStatus() != null ? p.getStatus().toUpperCase() : "READY";
                if ("ERROR".equals(status) || "OFFLINE".equals(status)) {
                    String detail = (p.getAlerts() != null && !p.getAlerts().isEmpty())
                            ? String.join("; ", p.getAlerts())
                            : status;
                    triggerAlert(p, status, detail);
                }
                if (p.getToners() != null) {
                    p.getToners().forEach(t -> {
                        if (t.getLevelPercent() >= 0 && t.getLevelPercent() <= 10) {
                            triggerAlert(p, "LOW_TONER_" + t.getName(),
                                    t.getName() + " toner critically low (" + t.getLevelPercent() + "%)");
                        }
                    });
                }
            }
        } catch (Exception ex) {
            log.debug("[IT ALERT] Fleet alert check skipped: {}", ex.getMessage());
        }
    }

    private void triggerAlert(PrinterMonitoringDto p, String alertType, String detail) {
        String key = p.getIpAddress() + "|" + alertType;
        long now = System.currentTimeMillis();
        Long prev = lastAlertSentMs.get(key);
        if (prev != null && (now - prev) < COOLDOWN_MS) {
            return;
        }
        lastAlertSentMs.put(key, now);

        String msg = "[" + p.getPrinterCode() + " - " + p.getName() + " (" + p.getIpAddress() + ")] " + alertType + ": " + detail;
        log.warn("[IT ALERT] {}", msg);
        auditService.logEvent("IT_ALERT_TRIGGERED", "SYSTEM", "watchdog", null,
                p.getPrinterCode(), p.getIpAddress(), msg, "WARNING");

        SystemSettingsEntity settings = systemSettingsService.getOrCreateSettings();
        String recipient = extractEmail(settings.getSupportContact());
        if (recipient != null && settings.getSmtpHost() != null && !settings.getSmtpHost().isBlank()) {
            String body = "nexPrint Hardware Alert\nTime: " + Instant.now() + "\nPrinter: " + p.getName()
                    + " (" + p.getPrinterCode() + " / " + p.getIpAddress() + ")\nAlert: " + alertType + "\nDetails: " + detail;
            smtpEmailService.sendScanEmail(recipient, "nexPrint Alert: " + p.getPrinterCode() + " " + alertType,
                    "alert_" + p.getPrinterCode() + ".txt", body.getBytes(StandardCharsets.UTF_8),
                    "SYSTEM", p.getName(), settings);
        }
    }

    private String extractEmail(String text) {
        if (text == null || text.isBlank()) return null;
        Matcher m = EMAIL_PATTERN.matcher(text);
        return m.find() ? m.group() : null;
    }
}
