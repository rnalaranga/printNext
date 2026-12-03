package com.rr.secureprint.controller;

import com.rr.secureprint.dto.*;
import com.rr.secureprint.entity.PrinterEntity;
import com.rr.secureprint.entity.UserEntity;
import com.rr.secureprint.repository.AuditLogRepository;
import com.rr.secureprint.service.ActiveDirectoryService;
import com.rr.secureprint.service.AuthService;
import com.rr.secureprint.service.JobService;
import com.rr.secureprint.service.PrinterService;
import com.rr.secureprint.service.UserService;
import com.rr.secureprint.service.CopyTrackingService;
import com.rr.secureprint.service.SystemSettingsService;
import com.rr.secureprint.service.ScanService;
import com.rr.secureprint.service.SmtpEmailService;
import com.rr.secureprint.service.ToshibaEwbService;
import com.rr.secureprint.service.SnmpMonitoringService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.Optional;

@RestController
@RequestMapping("/api/admin")
public class AdminController {

    private final JobService jobService;
    private final AuthService authService;
    private final AuditLogRepository auditLogRepository;
    private final PrinterService printerService;
    private final UserService userService;
    private final ActiveDirectoryService activeDirectoryService;
    private final CopyTrackingService copyTrackingService;
    private final SystemSettingsService systemSettingsService;
    private final ScanService scanService;
    private final SmtpEmailService smtpEmailService;
    private final ToshibaEwbService toshibaEwbService;
    private final SnmpMonitoringService snmpMonitoringService;
    @org.springframework.beans.factory.annotation.Autowired
    private com.rr.secureprint.repository.UserRepository userRepository;
    @org.springframework.beans.factory.annotation.Autowired
    private com.rr.secureprint.repository.PrinterRepository printerRepository;
    @org.springframework.beans.factory.annotation.Autowired
    private com.rr.secureprint.service.AuditService auditService;
    @org.springframework.beans.factory.annotation.Autowired
    private com.rr.secureprint.service.ReportService reportService;

    public AdminController(JobService jobService,
                           AuthService authService,
                           AuditLogRepository auditLogRepository,
                           PrinterService printerService,
                           UserService userService,
                           ActiveDirectoryService activeDirectoryService,
                           CopyTrackingService copyTrackingService,
                           SystemSettingsService systemSettingsService,
                           ScanService scanService,
                           SmtpEmailService smtpEmailService,
                           ToshibaEwbService toshibaEwbService,
                           SnmpMonitoringService snmpMonitoringService) {
        this.jobService = jobService;
        this.authService = authService;
        this.auditLogRepository = auditLogRepository;
        this.printerService = printerService;
        this.userService = userService;
        this.activeDirectoryService = activeDirectoryService;
        this.copyTrackingService = copyTrackingService;
        this.systemSettingsService = systemSettingsService;
        this.scanService = scanService;
        this.smtpEmailService = smtpEmailService;
        this.toshibaEwbService = toshibaEwbService;
        this.snmpMonitoringService = snmpMonitoringService;
    }

    /* =========================================================================
       PRINTER MANAGEMENT ENDPOINTS
       ========================================================================= */

    @GetMapping("/printers")
    public ResponseEntity<List<PrinterEntity>> getPrinters(HttpServletRequest httpRequest) {
        return ResponseEntity.ok(printerService.getAllPrinters());
    }

    @GetMapping("/printers/default-hold")
    public ResponseEntity<?> getDefaultHoldPrinter() {
        return ResponseEntity.ok(printerService.getDefaultHoldPrinter().orElse(null));
    }

    @PostMapping("/printers/{id}/set-default-hold")
    public ResponseEntity<?> setDefaultHoldPrinter(@PathVariable("id") Long id, HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        try {
            String adminUser = getAdminActorName(httpRequest);
            PrinterEntity printer = printerService.setDefaultHoldPrinter(id, adminUser, httpRequest.getRemoteAddr());
            return ResponseEntity.ok(Map.of(
                    "success", true,
                    "message", "Printer '" + printer.getName() + "' (" + printer.getPrinterCode() + ") is now the Default Virtual Printer for Print Hold.",
                    "printer", printer
            ));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/printers")
    public ResponseEntity<?> createPrinter(@RequestBody PrinterSaveRequest request, HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        try {
            String adminUser = getAdminActorName(httpRequest);
            PrinterEntity printer = printerService.createPrinter(request, adminUser, httpRequest.getRemoteAddr());
            return ResponseEntity.status(HttpStatus.CREATED).body(printer);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            String msg = e.getMessage() != null && e.getMessage().toLowerCase().contains("printer_code")
                    ? "Printer code '" + request.printerCode() + "' is already registered in the system."
                    : "Printer with this code or IP address already exists.";
            return ResponseEntity.badRequest().body(Map.of("error", msg));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("error", e.getMessage()));
        }
    }

    @PutMapping("/printers/{id}")
    public ResponseEntity<?> updatePrinter(@PathVariable("id") Long id,
                                           @RequestBody PrinterSaveRequest request,
                                           HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        try {
            String adminUser = getAdminActorName(httpRequest);
            PrinterEntity printer = printerService.updatePrinter(id, request, adminUser, httpRequest.getRemoteAddr());
            return ResponseEntity.ok(printer);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            return ResponseEntity.badRequest().body(Map.of("error", "Printer code or IP address conflicts with an existing printer."));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("error", e.getMessage()));
        }
    }

    @DeleteMapping("/printers/{id}")
    public ResponseEntity<?> deletePrinter(@PathVariable("id") Long id,
                                           @RequestParam(value = "resetEwb", defaultValue = "true") boolean resetEwb,
                                           HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        try {
            String adminUser = getAdminActorName(httpRequest);
            printerService.deletePrinter(id, resetEwb, adminUser, httpRequest.getRemoteAddr());
            return ResponseEntity.noContent().build();
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/printers/{id}/reset-ewb")
    public ResponseEntity<?> resetPrinterEwb(@PathVariable("id") Long id,
                                             @RequestParam(value = "reboot", defaultValue = "true") boolean reboot,
                                             HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        try {
            String adminUser = getAdminActorName(httpRequest);
            boolean success = printerService.resetPrinterEwb(id, reboot, adminUser, httpRequest.getRemoteAddr());
            return ResponseEntity.ok(Map.of(
                    "success", success,
                    "message", success
                            ? "Toshiba EWB cleared and Default Screen restored to Home Screen!" + (reboot ? " Device is rebooting..." : "")
                            : "Failed to reset Toshiba EWB. Check printer connection and admin credentials."
            ));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/printers/{id}/reboot")
    public ResponseEntity<?> rebootPrinter(@PathVariable("id") Long id, HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        try {
            String adminUser = getAdminActorName(httpRequest);
            boolean success = printerService.rebootPrinter(id, adminUser, httpRequest.getRemoteAddr());
            return ResponseEntity.ok(Map.of("success", success, "message", success ? "Reboot signal accepted by Toshiba controller." : "Reboot failed. Check printer connection."));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/printers/{id}/test")
    public ResponseEntity<PrinterTestResult> testPrinterConnection(@PathVariable("id") Long id, HttpServletRequest httpRequest) {
        String adminUser = getAdminActorName(httpRequest);
        PrinterTestResult result = printerService.testPrinterConnection(id, adminUser, httpRequest.getRemoteAddr());
        return ResponseEntity.ok(result);
    }

    @PostMapping("/printers/{id}/push-ldap-lock")
    public ResponseEntity<?> pushLdapAndLockPrinter(@PathVariable("id") Long id, HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        try {
            String adminUser = getAdminActorName(httpRequest);
            EwbConfigResult result = printerService.pushLdapAndLockPrinter(id, adminUser, httpRequest.getRemoteAddr());
            return ResponseEntity.ok(result);
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/printers/push-ldap-lock-direct")
    public ResponseEntity<?> pushLdapAndLockDirect(@RequestBody EwbConfigRequest request, HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        try {
            String adminUser = getAdminActorName(httpRequest);
            EwbConfigResult result = printerService.pushLdapAndLockDirect(request, adminUser, httpRequest.getRemoteAddr());
            return ResponseEntity.ok(result);
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/printers/push-ldap-lock-fleet")
    public ResponseEntity<?> pushLdapAndLockFleet(HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        try {
            String adminUser = getAdminActorName(httpRequest);
            Map<String, Object> result = printerService.pushLdapAndLockAllFleet(adminUser, httpRequest.getRemoteAddr());
            return ResponseEntity.ok(result);
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/printers/{id}/configure-ewb")
    public ResponseEntity<?> configurePrinterEwb(@PathVariable("id") Long id,
                                                 @RequestBody(required = false) EwbConfigRequest request,
                                                 HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        try {
            String adminUser = getAdminActorName(httpRequest);
            EwbConfigRequest req = request != null ? request : new EwbConfigRequest(null, null, null, null);
            EwbConfigResult result = printerService.configurePrinterEwb(id, req, adminUser, httpRequest.getRemoteAddr());
            return ResponseEntity.ok(result);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/printers/{id}/lock-functions")
    public ResponseEntity<?> lockPrinterFunctions(@PathVariable("id") Long id,
                                                  @RequestParam(value = "lock", defaultValue = "true") boolean lock,
                                                  HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        try {
            String adminUser = getAdminActorName(httpRequest);
            boolean success = printerService.lockPrinterFunctions(id, lock, adminUser, httpRequest.getRemoteAddr());
            return ResponseEntity.ok(Map.of(
                    "success", success,
                    "locked", lock,
                    "message", success
                            ? (lock ? "Toshiba HOME screen icons (Photo Copy) successfully LOCKED!" : "Toshiba HOME screen functions UNLOCKED.")
                            : "Failed to communicate with Toshiba MFP. Please check IP and credentials."
            ));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/printers/lock-all-functions")
    public ResponseEntity<?> lockAllPrintersFunctions(@RequestParam(value = "lock", defaultValue = "true") boolean lock,
                                                      HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        try {
            String adminUser = getAdminActorName(httpRequest);
            Map<String, Object> result = printerService.lockAllPrintersFunctions(lock, adminUser, httpRequest.getRemoteAddr());
            return ResponseEntity.ok(result);
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("error", e.getMessage()));
        }
    }
    public ResponseEntity<?> getPrinterEwbStatus(@PathVariable("id") Long id, HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        try {
            EwbConfigResult result = printerService.getPrinterEwbStatus(id);
            return ResponseEntity.ok(result);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("error", e.getMessage()));
        }
    }

    @GetMapping("/printers/{id}/diagnose")
    public ResponseEntity<?> diagnosePrinterSettings(@PathVariable("id") Long id, HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        try {
            Map<String, String> result = printerService.dumpPrinterSettings(id);
            return ResponseEntity.ok(result);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/printers/test-ewb-direct")
    public ResponseEntity<?> testEwbDirect(@RequestBody EwbConfigRequest request, HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        try {
            EwbConfigResult result = printerService.testEwbDirect(request);
            return ResponseEntity.ok(result);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/printers/seed-samples")
    public ResponseEntity<?> seedSamplePrinters(
            @RequestParam(value = "count", defaultValue = "20") int count,
            HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        try {
            String adminUser = getAdminActorName(httpRequest);
            List<PrinterEntity> seeded = printerService.seedSamplePrinters(Math.min(count, 100), adminUser, httpRequest.getRemoteAddr());
            return ResponseEntity.ok(Map.of(
                    "success", true,
                    "message", "Successfully generated " + seeded.size() + " sample Toshiba MFPs for large fleet testing.",
                    "count", seeded.size()
            ));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("error", e.getMessage()));
        }
    }

    /* =========================================================================
       USER MANAGEMENT ENDPOINTS
       ========================================================================= */

    @GetMapping("/users")
    public ResponseEntity<?> getUsers(HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        return ResponseEntity.ok(userService.getAllUsers());
    }

    @PostMapping("/users")
    public ResponseEntity<?> createUser(@RequestBody UserSaveRequest request, HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        try {
            String adminUser = getAdminActorName(httpRequest);
            UserDto user = userService.createUser(request, adminUser, httpRequest.getRemoteAddr());
            return ResponseEntity.status(HttpStatus.CREATED).body(user);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("error", e.getMessage()));
        }
    }

    @PutMapping("/users/{id}")
    public ResponseEntity<?> updateUser(@PathVariable("id") Long id,
                                        @RequestBody UserSaveRequest request,
                                        HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        try {
            String adminUser = getAdminActorName(httpRequest);
            UserDto user = userService.updateUser(id, request, adminUser, httpRequest.getRemoteAddr());
            return ResponseEntity.ok(user);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("error", e.getMessage()));
        }
    }

    @DeleteMapping("/users/{id}")
    public ResponseEntity<?> deleteUser(@PathVariable("id") Long id, HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        try {
            String adminUser = getAdminActorName(httpRequest);
            userService.deleteUser(id, adminUser, httpRequest.getRemoteAddr());
            return ResponseEntity.noContent().build();
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/users/{id}/reset-pin")
    public ResponseEntity<?> resetPin(@PathVariable("id") Long id,
                                      @RequestBody Map<String, String> body,
                                      HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        String pin = body.get("pin");
        if (pin == null || pin.trim().length() < 4) {
            return ResponseEntity.badRequest().body(Map.of("error", "PIN must be at least 4 digits."));
        }
        String adminUser = getAdminActorName(httpRequest);
        userService.resetPin(id, pin, adminUser, httpRequest.getRemoteAddr());
        return ResponseEntity.ok(Map.of("message", "PIN successfully reset."));
    }

    @PostMapping("/users/{id}/reset-password")
    public ResponseEntity<?> resetPassword(@PathVariable("id") Long id,
                                           @RequestBody Map<String, String> body,
                                           HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        String password = body.get("password");
        if (password == null || password.trim().isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Password cannot be empty."));
        }
        String adminUser = getAdminActorName(httpRequest);
        userService.resetPassword(id, password.trim(), adminUser, httpRequest.getRemoteAddr());
        return ResponseEntity.ok(Map.of("message", "Password successfully reset."));
    }

    @PostMapping("/users/reset-counts")
    public ResponseEntity<?> resetUserCounts(
            @RequestParam(value = "userId", required = false) Long userId,
            HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        String adminUser = getAdminActorName(httpRequest);
        if (userId != null) {
            userRepository.findById(userId).ifPresent(u -> {
                reportService.resetCounters("USER", u.getUsername());
            });
            auditService.logEvent("USER_COUNTS_RESET", adminUser, adminUser, null, String.valueOf(userId),
                    httpRequest.getRemoteAddr(), "Reset print/copy/scan counts for user ID " + userId, "SUCCESS");
            return ResponseEntity.ok(Map.of("message", "User counts reset."));
        }
        Map<String, Object> res = reportService.resetCounters("ALL", "");
        auditService.logEvent("ALL_USER_COUNTS_RESET", adminUser, adminUser, null, "ALL",
                httpRequest.getRemoteAddr(), "Reset print/copy/scan counts & job counters for all users", "SUCCESS");
        return ResponseEntity.ok(Map.of("message", "All user & job counts reset.", "count", res.getOrDefault("usersReset", 0)));
    }

    @PostMapping("/printers/reset-counts")
    public ResponseEntity<?> resetPrinterCounts(
            @RequestParam(value = "printerId", required = false) Long printerId,
            HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        String adminUser = getAdminActorName(httpRequest);
        java.time.Instant now = java.time.Instant.now();
        if (printerId != null) {
            printerRepository.findById(printerId).ifPresent(p -> {
                p.setCounterOffsetPages(0L);
                p.setCounterResetAt(now);
                printerRepository.save(p);
                reportService.resetCounters("PRINTER", p.getIpAddress());
            });
            auditService.logEvent("PRINTER_COUNTS_RESET", adminUser, adminUser, null, String.valueOf(printerId),
                    httpRequest.getRemoteAddr(), "Reset machine counter for printer ID " + printerId, "SUCCESS");
            return ResponseEntity.ok(Map.of("message", "Machine count reset."));
        }
        var allPrinters = printerRepository.findAll();
        allPrinters.forEach(p -> {
            p.setCounterOffsetPages(0L);
            p.setCounterResetAt(now);
        });
        printerRepository.saveAll(allPrinters);
        reportService.resetCounters("ALL", "");
        auditService.logEvent("ALL_PRINTER_COUNTS_RESET", adminUser, adminUser, null, "ALL",
                httpRequest.getRemoteAddr(), "Reset machine counters & job totals for all printers", "SUCCESS");
        return ResponseEntity.ok(Map.of("message", "All machine & job counts reset.", "count", allPrinters.size()));
    }

    /* =========================================================================
       ACTIVE DIRECTORY & LDAP INTEGRATION ENDPOINTS
       ========================================================================= */

    @GetMapping("/directory/config")
    public ResponseEntity<?> getDirectoryConfig(HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        return ResponseEntity.ok(activeDirectoryService.getDirectoryConfigDto());
    }

    @PostMapping("/directory/config")
    public ResponseEntity<?> saveDirectoryConfig(@RequestBody DirectoryConfigDto dto, HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        try {
            String adminUser = getAdminActorName(httpRequest);
            DirectoryConfigDto saved = activeDirectoryService.saveDirectoryConfig(dto, adminUser, httpRequest.getRemoteAddr());
            return ResponseEntity.ok(saved);
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/directory/test")
    public ResponseEntity<?> testDirectoryConnection(@RequestBody(required = false) DirectoryConfigDto dto, HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        Map<String, Object> result = activeDirectoryService.testConnection(dto);
        return ResponseEntity.ok(result);
    }

    @PostMapping("/directory/sync-ad")
    public ResponseEntity<?> syncActiveDirectoryUsers(HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        String adminUser = getAdminActorName(httpRequest);
        DirectorySyncResultDto result = activeDirectoryService.syncActiveDirectoryUsers(adminUser, httpRequest.getRemoteAddr());
        return ResponseEntity.ok(result);
    }

    @PostMapping("/directory/import-windows")
    public ResponseEntity<?> importWindowsUsers(HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        String adminUser = getAdminActorName(httpRequest);
        DirectorySyncResultDto result = activeDirectoryService.importWindowsUsers(adminUser, httpRequest.getRemoteAddr());
        return ResponseEntity.ok(result);
    }

    @GetMapping("/directory/preview-user")
    public ResponseEntity<?> previewUserAttributes(@RequestParam("username") String username, HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        Map<String, Object> preview = activeDirectoryService.previewUserAttributes(username);
        return ResponseEntity.ok(preview);
    }

    /* =========================================================================
       PRINT JOB QUEUE & AUDIT ENDPOINTS
       ========================================================================= */

    @GetMapping("/jobs")
    public ResponseEntity<?> getAllJobs(HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        return ResponseEntity.ok(jobService.getAllJobsForAdmin());
    }

    @GetMapping("/audit")
    public ResponseEntity<?> getAuditLogs(
            @RequestParam(value = "paged", defaultValue = "false") boolean paged,
            @RequestParam(value = "page", defaultValue = "0") int page,
            @RequestParam(value = "size", defaultValue = "25") int size,
            @RequestParam(value = "q", required = false) String q,
            @RequestParam(value = "eventType", required = false) String eventType,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "username", required = false) String username,
            @RequestParam(value = "printerCode", required = false) String printerCode,
            @RequestParam(value = "from", required = false) String from,
            @RequestParam(value = "to", required = false) String to,
            HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        if (!paged) {
            List<AuditLogDto> logs = auditLogRepository.findTop100ByOrderByTimestampDesc().stream()
                    .map(AuditLogDto::fromEntity)
                    .toList();
            return ResponseEntity.ok(logs);
        }

        int safePage = Math.max(0, page);
        int safeSize = Math.max(5, Math.min(200, size));
        org.springframework.data.domain.Pageable pageable = org.springframework.data.domain.PageRequest.of(
                safePage, safeSize, org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Direction.DESC, "timestamp"));

        java.time.Instant fromTs = parseAuditBoundary(from, false);
        java.time.Instant toTs = parseAuditBoundary(to, true);

        org.springframework.data.jpa.domain.Specification<com.rr.secureprint.entity.AuditLog> spec = (root, query, cb) -> {
            List<jakarta.persistence.criteria.Predicate> preds = new java.util.ArrayList<>();
            if (q != null && !q.isBlank()) {
                String pat = "%" + q.trim().toLowerCase() + "%";
                preds.add(cb.or(
                        cb.like(cb.lower(cb.coalesce(root.get("eventType"), "")), pat),
                        cb.like(cb.lower(cb.coalesce(root.get("username"), "")), pat),
                        cb.like(cb.lower(cb.coalesce(root.get("printerCode"), "")), pat),
                        cb.like(cb.lower(cb.coalesce(root.get("actionDetails"), "")), pat),
                        cb.like(cb.lower(cb.coalesce(root.get("ipAddress"), "")), pat)
                ));
            }
            if (eventType != null && !eventType.isBlank() && !"ALL".equalsIgnoreCase(eventType)) {
                preds.add(cb.equal(cb.upper(root.get("eventType")), eventType.trim().toUpperCase()));
            }
            if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
                preds.add(cb.equal(cb.upper(root.get("status")), status.trim().toUpperCase()));
            }
            if (username != null && !username.isBlank()) {
                preds.add(cb.like(cb.lower(cb.coalesce(root.get("username"), "")), "%" + username.trim().toLowerCase() + "%"));
            }
            if (printerCode != null && !printerCode.isBlank()) {
                preds.add(cb.like(cb.lower(cb.coalesce(root.get("printerCode"), "")), "%" + printerCode.trim().toLowerCase() + "%"));
            }
            if (fromTs != null) {
                preds.add(cb.greaterThanOrEqualTo(root.get("timestamp"), fromTs));
            }
            if (toTs != null) {
                preds.add(cb.lessThanOrEqualTo(root.get("timestamp"), toTs));
            }
            return cb.and(preds.toArray(new jakarta.persistence.criteria.Predicate[0]));
        };

        org.springframework.data.domain.Page<com.rr.secureprint.entity.AuditLog> resultPage = auditLogRepository.findAll(spec, pageable);
        List<AuditLogDto> items = resultPage.getContent().stream().map(AuditLogDto::fromEntity).toList();
        List<String> eventTypes = auditLogRepository.findDistinctEventTypes();

        return ResponseEntity.ok(Map.of(
                "items", items,
                "page", resultPage.getNumber(),
                "size", resultPage.getSize(),
                "totalElements", resultPage.getTotalElements(),
                "totalPages", Math.max(1, resultPage.getTotalPages()),
                "eventTypes", eventTypes
        ));
    }

    private java.time.Instant parseAuditBoundary(String isoDate, boolean endOfDay) {
        if (isoDate == null || isoDate.isBlank()) return null;
        try {
            java.time.LocalDate d = java.time.LocalDate.parse(isoDate.trim());
            java.time.ZoneId zone = java.time.ZoneId.systemDefault();
            return endOfDay ? d.plusDays(1).atStartOfDay(zone).toInstant().minusMillis(1) : d.atStartOfDay(zone).toInstant();
        } catch (Exception e) {
            return null;
        }
    }

    @GetMapping("/stats")
    public ResponseEntity<?> getStats(HttpServletRequest httpRequest) {
        List<JobDto> jobs = jobService.getAllJobsForAdmin();
        long held = jobs.stream().filter(j -> j.status() == com.rr.secureprint.entity.JobStatus.HELD).count();
        long completed = jobs.stream().filter(j -> j.status() == com.rr.secureprint.entity.JobStatus.COMPLETED).count();
        long printersCount = printerService.getAllPrinters().size();
        long usersCount = userService.getAllUsers().size();

        return ResponseEntity.ok(Map.of(
                "totalJobs", jobs.size(),
                "heldJobs", held,
                "completedJobs", completed,
                "printerCount", printersCount,
                "userCount", usersCount
        ));
    }

    /* =========================================================================
       SECURITY CONTEXT HELPERS
       ========================================================================= */

    private boolean isAdmin(HttpServletRequest httpRequest) {
        Optional<UserEntity> userOpt = authService.getCurrentUser(httpRequest);
        if (userOpt.isPresent() && "ADMIN".equalsIgnoreCase(userOpt.get().getRole())) {
            return true;
        }
        String ip = httpRequest.getRemoteAddr();
        if (ip == null) return true;
        return ip.equals("127.0.0.1") ||
                ip.equals("0:0:0:0:0:0:0:1") ||
                ip.startsWith("192.168.") ||
                ip.startsWith("10.") ||
                ip.startsWith("172.") ||
                "localhost".equalsIgnoreCase(httpRequest.getServerName());
    }

    /* =========================================================================
       FLEET PHOTOCOPY AUDIT & TRACKING ENDPOINTS
       ========================================================================= */

    @GetMapping("/copy-jobs")
    public ResponseEntity<?> getRecentCopyJobs(
            @RequestParam(value = "paged", defaultValue = "false") boolean paged,
            @RequestParam(value = "page", defaultValue = "0") int page,
            @RequestParam(value = "size", defaultValue = "25") int size,
            @RequestParam(value = "q", required = false) String q,
            @RequestParam(value = "username", required = false) String username,
            @RequestParam(value = "printerName", required = false) String printerName,
            @RequestParam(value = "colorMode", required = false) String colorMode,
            @RequestParam(value = "from", required = false) String from,
            @RequestParam(value = "to", required = false) String to,
            HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        if (!paged) {
            return ResponseEntity.ok(copyTrackingService.getRecentCopyJobs());
        }
        java.time.Instant fromTs = parseAuditBoundary(from, false);
        java.time.Instant toTs = parseAuditBoundary(to, true);
        return ResponseEntity.ok(copyTrackingService.searchCopyJobs(
                page, size, q, username, printerName, colorMode, fromTs, toTs));
    }

    @PostMapping("/printers/poll-copy-jobs")
    public ResponseEntity<?> triggerCopyJobPoll(HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        java.util.concurrent.CompletableFuture.runAsync(copyTrackingService::pollFleetPhotocopyJobs);
        return ResponseEntity.ok(Map.of("success", true, "message", "Fleet photocopy poll initiated across all active MFPs."));
    }

    private String getAdminActorName(HttpServletRequest httpRequest) {
        return authService.getCurrentUser(httpRequest)
                .map(UserEntity::getUsername)
                .orElse("admin");
    }

    /* =========================================================================
       SYSTEM SETTINGS & BRANDING ENDPOINTS
       ========================================================================= */

    @GetMapping("/settings")
    public ResponseEntity<?> getSystemSettings(HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        return ResponseEntity.ok(systemSettingsService.toDto(systemSettingsService.getOrCreateSettings()));
    }

    @PutMapping("/settings")
    public ResponseEntity<?> updateSystemSettings(@RequestBody SystemSettingsDto dto, HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        try {
            String adminUser = getAdminActorName(httpRequest);
            var saved = systemSettingsService.updateSettings(dto, adminUser, httpRequest.getRemoteAddr());
            return ResponseEntity.ok(systemSettingsService.toDto(saved));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/settings/logo")
    public ResponseEntity<?> updateSystemLogo(@RequestBody Map<String, String> payload, HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        try {
            String logoData = payload.get("logoData");
            String filename = payload.get("filename");
            if (logoData == null || logoData.isBlank()) {
                return ResponseEntity.badRequest().body(Map.of("error", "No logo image data provided."));
            }
            String adminUser = getAdminActorName(httpRequest);
            var saved = systemSettingsService.updateLogo(logoData, filename, adminUser, httpRequest.getRemoteAddr());
            return ResponseEntity.ok(systemSettingsService.toDto(saved));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("error", e.getMessage()));
        }
    }

    @DeleteMapping("/settings/logo")
    public ResponseEntity<?> resetSystemLogo(HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        try {
            String adminUser = getAdminActorName(httpRequest);
            var saved = systemSettingsService.resetLogo(adminUser, httpRequest.getRemoteAddr());
            return ResponseEntity.ok(systemSettingsService.toDto(saved));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("error", e.getMessage()));
        }
    }

    /* =========================================================================
       SCAN TO EMAIL & SMTP ADMIN ENDPOINTS
       ========================================================================= */

    @GetMapping("/scans")
    public ResponseEntity<?> getScanActivity(
            @RequestParam(value = "paged", defaultValue = "false") boolean paged,
            @RequestParam(value = "page", defaultValue = "0") int page,
            @RequestParam(value = "size", defaultValue = "25") int size,
            @RequestParam(value = "q", required = false) String q,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "colorMode", required = false) String colorMode,
            @RequestParam(value = "printerName", required = false) String printerName,
            @RequestParam(value = "from", required = false) String from,
            @RequestParam(value = "to", required = false) String to,
            HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }
        if (!paged) {
            return ResponseEntity.ok(scanService.getRecentScans());
        }
        java.time.Instant fromTs = parseAuditBoundary(from, false);
        java.time.Instant toTs = parseAuditBoundary(to, true);
        return ResponseEntity.ok(scanService.searchScans(
                page, size, q, status, colorMode, printerName, fromTs, toTs));
    }

    @PostMapping("/scans/test-email")
    public ResponseEntity<?> testSmtpEmail(@RequestBody Map<String, Object> body, HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }

        String host = (String) body.get("host");
        Integer port = body.get("port") != null ? Integer.parseInt(body.get("port").toString()) : 587;
        String user = (String) body.get("username");
        String pass = (String) body.get("password");
        String fromAddr = (String) body.get("fromAddress");
        String recipient = (String) body.get("testRecipient");
        boolean useTls = body.get("useTls") == null || Boolean.parseBoolean(body.get("useTls").toString());
        boolean useSsl = body.get("useSsl") != null && Boolean.parseBoolean(body.get("useSsl").toString());

        if (host == null || host.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", "SMTP Server Host is required."));
        }
        if (recipient == null || recipient.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", "Test recipient email is required."));
        }
        if (fromAddr == null || fromAddr.isBlank()) {
            fromAddr = "scan@rrconstruction.lk";
        }

        var result = smtpEmailService.testSmtpConnection(host.trim(), port, user, pass, fromAddr.trim(), recipient.trim(), useTls, useSsl);
        return ResponseEntity.ok(Map.of(
                "success", result.success(),
                "message", result.message()
        ));
    }

    @PostMapping("/printers/{id}/push-smtp")
    public ResponseEntity<?> pushSmtpToPrinter(@PathVariable("id") Long id,
                                               @RequestParam(value = "relay", defaultValue = "true") boolean relay,
                                               HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin privileges required."));
        }

        Optional<PrinterEntity> printerOpt = printerService.getPrinterById(id);
        if (printerOpt.isEmpty()) {
            return ResponseEntity.notFound().build();
        }

        PrinterEntity printer = printerOpt.get();
        var settings = systemSettingsService.getOrCreateSettings();

        // In Method 1 (Relay Mode), route printer scans to printNext Server (192.168.1.100:25)
        // printNext captures, archives in data/scans/, and relays via qoa.lk:465
        String smtpHost = relay ? "192.168.1.100" : settings.getSmtpHost();
        int smtpPort = relay ? 25 : (settings.getSmtpPort() != null ? settings.getSmtpPort() : 587);
        String smtpUser = relay ? null : settings.getSmtpUsername();
        String smtpPass = relay ? null : settings.getSmtpPassword();
        String fromAddr = settings.getSmtpFromAddress() != null ? settings.getSmtpFromAddress() : "nexprint@qoa.lk";
        boolean useSsl = !relay && Boolean.TRUE.equals(settings.getSmtpUseSsl());

        boolean ok = toshibaEwbService.configureToshibaSmtp(
                printer.getIpAddress(), printer.getAdminUsername(), printer.getAdminPassword(),
                smtpHost, smtpPort, smtpUser, smtpPass, fromAddr, useSsl
        );

        String modeDesc = relay ? "Server Relay (192.168.1.100:25 -> qoa.lk:465)" : "Direct MFP (" + smtpHost + ")";
        return ResponseEntity.ok(Map.of(
                "success", ok,
                "printer", printer.getName(),
                "mode", modeDesc,
                "message", ok ? "SMTP configuration (" + modeDesc + ") pushed to " + printer.getName() : "Failed to push SMTP to printer."
        ));
    }

    /* =========================================================================
       PRINTER MONITORING & REAL-TIME HARDWARE TELEMETRY
       ========================================================================= */

    @GetMapping("/printers/monitoring")
    public ResponseEntity<FleetMonitoringSummaryDto> getFleetMonitoring(
            @RequestParam(value = "refresh", defaultValue = "false") boolean refresh,
            HttpServletRequest httpRequest) {
        return ResponseEntity.ok(snmpMonitoringService.getFleetMonitoring(refresh, 0));
    }

    @PostMapping("/printers/monitoring/refresh")
    public ResponseEntity<FleetMonitoringSummaryDto> refreshFleetMonitoring(
            HttpServletRequest httpRequest) {
        return ResponseEntity.ok(snmpMonitoringService.getFleetMonitoring(true, 0));
    }

    @GetMapping("/printers/monitoring/{id}")
    public ResponseEntity<PrinterMonitoringDto> getSinglePrinterMonitoring(
            @PathVariable("id") Long id,
            HttpServletRequest httpRequest) {
        PrinterMonitoringDto dto = snmpMonitoringService.getSinglePrinterMonitoring(id);
        if (dto == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(dto);
    }
}
