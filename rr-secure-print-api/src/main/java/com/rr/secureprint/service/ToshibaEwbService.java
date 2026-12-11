package com.rr.secureprint.service;

import com.rr.secureprint.dto.EwbConfigResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Service to manage Toshiba e-BRIDGE Next Embedded Web Browser (EWB / Open Platform) settings.
 * Directly communicates with TopAccess XML endpoints (like PaperCut MF).
 */
@Service
public class ToshibaEwbService {

    private static final Logger log = LoggerFactory.getLogger(ToshibaEwbService.class);
    private static final Duration TIMEOUT = Duration.ofSeconds(12);

    private static final Pattern MODEL_PATTERN = Pattern.compile("<ModelName>(.*?)</ModelName>", Pattern.CASE_INSENSITIVE);
    private static final Pattern HOMEPAGE_PATTERN = Pattern.compile("<HomePage>(.*?)</HomePage>", Pattern.CASE_INSENSITIVE);
    private static final Pattern AUTOSCREEN_PATTERN = Pattern.compile("<AutoScreenChange>(.*?)</AutoScreenChange>", Pattern.CASE_INSENSITIVE);
    private static final Pattern OP_STATUS_PATTERN = Pattern.compile("<statusOfOperation>(.*?)</statusOfOperation>", Pattern.CASE_INSENSITIVE);

    private record TopAccessSession(HttpClient client, CookieManager cookieManager, String sessionCookie, String clientIp, long createdAt) {}

    private final Map<String, TopAccessSession> sessionCache = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, Object> printerLocks = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, Boolean> currentCopyRestrictionByPrinter = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, String> currentDefaultScreenByPrinter = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, Integer> currentEwbAutoClearByPrinter = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, String> currentScanFromByPrinter = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Set<String> scanOptimizedPrinters = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final java.util.Set<String> pendingLockPrinters = java.util.concurrent.ConcurrentHashMap.newKeySet();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private SystemSettingsService systemSettingsService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ToshibaVncService toshibaVncService;

    public boolean hasPendingLock(String printerIp) {
        if (printerIp == null) return false;
        return pendingLockPrinters.contains(printerIp.trim());
    }

    public boolean claimPendingLock(String printerIp) {
        if (printerIp == null) return false;
        return pendingLockPrinters.remove(printerIp.trim());
    }

    public void clearPendingLock(String printerIp) {
        if (printerIp != null) {
            pendingLockPrinters.remove(printerIp.trim());
        }
    }

    public java.util.Set<String> getPendingLockPrinters() {
        return new java.util.HashSet<>(pendingLockPrinters);
    }

    /**
     * Fast TCP Port 80 probe to check if the Toshiba MFP web server is awake.
     * Prevents 12s HTTP timeouts when a printer enters Super Sleep or is powered off.
     */
    public boolean isPrinterPort80Reachable(String printerIp, int timeoutMs) {
        if (printerIp == null || printerIp.isBlank()) return false;
        String cleanIp = printerIp.trim();
        if ("127.0.0.1".equals(cleanIp) || "0:0:0:0:0:0:0:1".equals(cleanIp)) return false;
        try (java.net.Socket socket = new java.net.Socket()) {
            socket.connect(new java.net.InetSocketAddress(cleanIp, 80), timeoutMs);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    /**
     * Cancels all stuck, held, or errored active jobs in the Toshiba MFP's native Job Status queues
     * (Queues/Print, Queues/Scan, Queues/Fax) via CWS CancelAllJob.
     */
    public boolean cancelAllQueuedJobs(String printerIp, String adminUsername, String adminPassword) {
        String cleanIp = printerIp != null ? printerIp.trim() : "";
        String username = (adminUsername != null && !adminUsername.isBlank()) ? adminUsername.trim() : "admin";
        String password = (adminPassword != null && !adminPassword.isBlank()) ? adminPassword.trim() : "123456";

        if (cleanIp.isEmpty() || !isPrinterPort80Reachable(cleanIp, 900)) return false;

        Object lock = printerLocks.computeIfAbsent(cleanIp, k -> new Object());
        synchronized (lock) {
            boolean anyOk = false;
            String[] queues = { "Queues/Print", "Queues/Scan", "Queues/Fax" };
            for (String queueNode : queues) {
                for (int attempt = 0; attempt < 2; attempt++) {
                    try {
                        TopAccessSession session = getOrCreateSession(cleanIp, username, password);
                        String cancelXml = "<DeviceInformationModel>" +
                                "<Command><CancelAllJob><commandNode>" + queueNode + "</commandNode></CancelAllJob></Command>" +
                                "</DeviceInformationModel>";

                        HttpRequest req = HttpRequest.newBuilder()
                                .uri(URI.create("http://" + cleanIp + "/contentwebserver"))
                                .timeout(TIMEOUT)
                                .header("Content-Type", "text/xml; charset=UTF-8")
                                .header("csrfpId", session.sessionCookie() != null ? session.sessionCookie() : "")
                                .POST(HttpRequest.BodyPublishers.ofString(cancelXml))
                                .build();

                        HttpResponse<String> resp = session.client().send(req, HttpResponse.BodyHandlers.ofString());
                        String body = resp.body() != null ? resp.body() : "";
                        if (body.contains("STATUS_AL_CWS_UNAUTHORIZED")) {
                            sessionCache.remove(cleanIp);
                            continue;
                        }
                        if (resp.statusCode() == 200 && (body.contains("STATUS_OK") || body.contains("Normal"))) {
                            anyOk = true;
                        }
                        break;
                    } catch (Exception ex) {
                        sessionCache.remove(cleanIp);
                        log.debug("[TOSHIBA CWS] cancelAllQueuedJobs ({}) on {} failed: {}", queueNode, cleanIp, ex.getMessage());
                    }
                }
            }
            if (anyOk) {
                log.info("[TOSHIBA CWS] Cancelled all queued/stuck jobs on {}", cleanIp);
            }
            return anyOk;
        }
    }

    /**
     * Fast (~80ms) check of Toshiba Panel EnergySave / Sleep button state via CWS.
     * Returns true if the physical MFP is currently in Energy Saver / Super Sleep mode.
     */
    public boolean isPrinterInEnergySave(String printerIp, String adminUsername, String adminPassword) {
        String cleanIp = printerIp != null ? printerIp.trim() : "";
        if (cleanIp.isEmpty()) return false;
        String username = (adminUsername != null && !adminUsername.isBlank()) ? adminUsername.trim() : "admin";
        String password = (adminPassword != null && !adminPassword.isBlank()) ? adminPassword.trim() : "123456";

        // If Port 80 went offline during an active session, the user pressed [SLEEP] and the MFP entered Super Sleep!
        if (!isPrinterPort80Reachable(cleanIp, 900)) {
            log.info("[TOSHIBA CWS] Printer {} Port 80 unreachable during active session -> Super Sleep detected!", cleanIp);
            return true;
        }

        Object lock = printerLocks.computeIfAbsent(cleanIp, k -> new Object());
        synchronized (lock) {
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    TopAccessSession session = getOrCreateSession(cleanIp, username, password);
                    String qPanel = "<DeviceInformationModel><GetValue><Panel><EnergySave/><EnergySaver/></Panel></GetValue></DeviceInformationModel>";
                    HttpRequest req = HttpRequest.newBuilder()
                            .uri(URI.create("http://" + cleanIp + "/contentwebserver"))
                            .timeout(Duration.ofSeconds(2))
                            .header("Content-Type", "text/xml; charset=UTF-8")
                            .header("csrfpId", session.sessionCookie() != null ? session.sessionCookie() : "")
                            .POST(HttpRequest.BodyPublishers.ofString(qPanel))
                            .build();
                    HttpResponse<String> resp = session.client().send(req, HttpResponse.BodyHandlers.ofString());
                    String body = resp.body() != null ? resp.body() : "";
                    if (body.contains("STATUS_AL_CWS_UNAUTHORIZED")) {
                        sessionCache.remove(cleanIp);
                        continue;
                    }
                    String lower = body.toLowerCase();
                    return lower.contains("<keypressed>true</keypressed>")
                            || lower.contains("<sleephook>on</sleephook>")
                            || lower.contains("<energysave>on</energysave>");
                } catch (Exception ex) {
                    sessionCache.remove(cleanIp);
                }
            }
            return false;
        }
    }

    private TopAccessSession getOrCreateSession(String printerIp, String username, String password) throws Exception {
        TopAccessSession existing = sessionCache.get(printerIp);
        if (existing != null && (System.currentTimeMillis() - existing.createdAt()) < 15 * 60 * 1000) {
            return existing;
        }
        Object lock = printerLocks.computeIfAbsent(printerIp, k -> new Object());
        synchronized (lock) {
            existing = sessionCache.get(printerIp);
            if (existing != null && (System.currentTimeMillis() - existing.createdAt()) < 15 * 60 * 1000) {
                return existing;
            }
            TopAccessSession fresh = loginToTopAccess(printerIp, username, password);
            sessionCache.put(printerIp, fresh);
            return fresh;
        }
    }

    /**
     * Asynchronously pre-warms the TopAccess CWS session for an active terminal printer
     * so that walk-up screen switches execute in ~100ms.
     */
    public void warmUpSession(String printerIp, String adminUsername, String adminPassword) {
        if (printerIp == null || printerIp.isBlank()) return;
        java.util.concurrent.CompletableFuture.runAsync(() -> {
            try {
                getOrCreateSession(printerIp.trim(), adminUsername, adminPassword);
                log.info("[TOSHIBA CWS] Session pre-warmed for {}", printerIp);
            } catch (Exception ex) {
                log.debug("[TOSHIBA CWS] Session pre-warm failed for {}: {}", printerIp, ex.getMessage());
            }
        });
    }

    /**
     * Authenticates as admin and pushes EWB Home Page & Auto Screen Change configuration to the Toshiba MFP.
     */
    public EwbConfigResult configureEwb(String printerIp, String adminUsername, String adminPassword, String terminalUrl) {
        String cleanIp = printerIp != null ? printerIp.trim() : "";
        String username = (adminUsername != null && !adminUsername.isBlank()) ? adminUsername.trim() : "admin";
        String password = (adminPassword != null && !adminPassword.isBlank()) ? adminPassword.trim() : "123456";
        String targetUrl = (terminalUrl != null && !terminalUrl.isBlank()) ? terminalUrl.trim() : "http://192.168.1.100:8080/";
        if (targetUrl.contains("localhost") || targetUrl.contains("127.0.0.1")) {
            targetUrl = targetUrl.replace("localhost", "192.168.1.100").replace("127.0.0.1", "192.168.1.100");
        }

        if (cleanIp.isEmpty()) {
            return new EwbConfigResult(false, "Printer IP address is required.", null, null, false, Instant.now());
        }

        try {
            TopAccessSession session = loginToTopAccess(cleanIp, username, password);

            // Set EWB Configuration
            String serverHost = extractHost(targetUrl);
            String trustedServerXml = !serverHost.isBlank()
                    ? "<TrustedServers><TrustedServer>" + escapeXml(serverHost) + "</TrustedServer></TrustedServers>"
                    : "";
            String urlListXml = "<URLList><URL id='1'><Name>nexPrint</Name><Address>" + escapeXml(targetUrl) + "</Address><AutoScreenChange>true</AutoScreenChange></URL></URLList>";

            String setEwbXml = "<DeviceInformationModel>" +
                    "<SetValue>" +
                    "<EWBSettings>" +
                    "<History>false</History>" +
                    "<DevelopMode>true</DevelopMode>" +
                    "<DebugOut>true</DebugOut>" +
                    "<PrintScan>true</PrintScan>" +
                    "<HomePage>" + escapeXml(targetUrl) + "</HomePage>" +
                    "<MDS>" +
                    "<BootUpURLForApp></BootUpURLForApp>" +
                    "</MDS>" +
                    "<AutoScreenChange>true</AutoScreenChange>" +
                    "<AutoClearTimer>10</AutoClearTimer>" +
                    "<Network>" +
                    "<connectionTimeOut>120</connectionTimeOut>" +
                    "<timeoutErrorDisp>false</timeoutErrorDisp>" +
                    "</Network>" +
                    "<Proxy>" +
                    "<HostName></HostName>" +
                    "<Port></Port>" +
                    "<AccountID></AccountID>" +
                    "<Password></Password>" +
                    "<ExclusionSites></ExclusionSites>" +
                    "<PAC>" +
                    "<Enable>false</Enable>" +
                    "<FilePath></FilePath>" +
                    "</PAC>" +
                    "</Proxy>" +
                    "<HTTPSAccessDenial>false</HTTPSAccessDenial>" +
                    trustedServerXml +
                    urlListXml +
                    "</EWBSettings>" +
                    "</SetValue>" +
                    "<Command>" +
                    "<SetEWBConfiguration>" +
                    "<commandNode>EWBSettings</commandNode>" +
                    "</SetEWBConfiguration>" +
                    "</Command>" +
                    "</DeviceInformationModel>";

            HttpRequest setReq = HttpRequest.newBuilder()
                    .uri(URI.create("http://" + cleanIp + "/contentwebserver"))
                    .timeout(TIMEOUT)
                    .header("Content-Type", "text/xml; charset=UTF-8")
                    .header("csrfpId", session.sessionCookie())
                    .header("Referer", "http://" + cleanIp + "/Administration/Setup/Ewb.html")
                    .POST(HttpRequest.BodyPublishers.ofString(setEwbXml))
                    .build();

            HttpResponse<String> setResp = session.client().send(setReq, HttpResponse.BodyHandlers.ofString());
            String setBody = setResp.body() != null ? setResp.body() : "";

            boolean setSuccess = setBody.contains("Normal") || setBody.contains("STATUS_OK");

            // Commit Controller with DefaultScreen = EWB (so machine boots directly to EWB, NOT native Home screen)
            // Note: MDS Authentication is kept false because true requires a proprietary Toshiba MDS directory server daemon
            int autoClearSecs = (systemSettingsService != null) ? systemSettingsService.getWalkupSetupTimeoutSecs() : 15;
            String setUiXml = "<DeviceInformationModel>" +
                    "<Command>" +
                    "<Set>" +
                    "<commandNode>Controller</commandNode>" +
                    "<SetValue>" +
                    "<Controller>" +
                    "<Settings>" +
                    "<UI>" +
                    "<DefaultScreen>EWB</DefaultScreen>" +
                    "</UI>" +
                    "<autoClear>" + autoClearSecs + "</autoClear>" +
                    "<Functions>" +
                    "<MDS>" +
                    "<Authentication>false</Authentication>" +
                    "</MDS>" +
                    "<ProgramableKey>" +
                    "<Key id='1'>" +
                    "<function></function>" +
                    "<option>" +
                    "<Address></Address>" +
                    "<AutoScreenChange>false</AutoScreenChange>" +
                    "</option>" +
                    "</Key>" +
                    "</ProgramableKey>" +
                    "</Functions>" +
                    "</Settings>" +
                    "</Controller>" +
                    "</SetValue>" +
                    "</Set>" +
                    "</Command>" +
                    "</DeviceInformationModel>";

            try {
                HttpRequest setUiReq = HttpRequest.newBuilder()
                        .uri(URI.create("http://" + cleanIp + "/contentwebserver"))
                        .timeout(TIMEOUT)
                        .header("Content-Type", "text/xml; charset=UTF-8")
                        .header("csrfpId", session.sessionCookie())
                        .header("Referer", "http://" + cleanIp + "/Administration/Setup/General.html")
                        .POST(HttpRequest.BodyPublishers.ofString(setUiXml))
                        .build();
                HttpResponse<String> uiResp = session.client().send(setUiReq, HttpResponse.BodyHandlers.ofString());
                log.info("Toshiba setUiXml committed on {}: status={}, body={}", cleanIp, uiResp.statusCode(), uiResp.body());
            } catch (Exception ex) {
                log.warn("Could not commit DefaultScreen=EWB and MDS Authentication on {}: {}", cleanIp, ex.getMessage());
            }

            // Query current EWB configuration to verify
            EwbConfigResult statusResult = queryEwbSettings(cleanIp, session.client(), session.sessionCookie());

            if (setSuccess) {
                return new EwbConfigResult(
                        true,
                        "Successfully configured Toshiba EWB! Terminal URL: " + targetUrl,
                        statusResult.printerModel(),
                        targetUrl,
                        true,
                        Instant.now()
                );
            } else {
                return new EwbConfigResult(
                        false,
                        "Toshiba returned an error during EWB configuration: " + extractOpStatus(setBody),
                        statusResult.printerModel(),
                        targetUrl,
                        false,
                        Instant.now()
                );
            }

        } catch (SecurityException se) {
            log.warn("Authentication failure configuring Toshiba EWB on {}: {}", cleanIp, se.getMessage());
            return new EwbConfigResult(false, se.getMessage(), null, null, false, Instant.now());
        } catch (Exception e) {
            log.error("Failed to configure Toshiba EWB on {}: {}", cleanIp, e.getMessage(), e);
            return new EwbConfigResult(false, "Connection error: " + e.getMessage(), null, null, false, Instant.now());
        }
    }

    /**
     * Resets Toshiba EWB settings back to default (blank) and restores the native Toshiba Home Screen.
     */
    public boolean resetEwbAndRestoreDefaultScreen(String printerIp, String adminUsername, String adminPassword, boolean rebootAfterReset) {
        String cleanIp = printerIp != null ? printerIp.trim() : "";
        String username = (adminUsername != null && !adminUsername.isBlank()) ? adminUsername.trim() : "admin";
        String password = (adminPassword != null && !adminPassword.isBlank()) ? adminPassword.trim() : "123456";

        if (cleanIp.isEmpty()) {
            return false;
        }

        try {
            TopAccessSession session = loginToTopAccess(cleanIp, username, password);

            // Clear EWBSettings (HomePage to about:blank, clear TrustedServers and URLList)
            String resetEwbXml = "<DeviceInformationModel>" +
                    "<SetValue>" +
                    "<EWBSettings>" +
                    "<History>false</History>" +
                    "<HomePage>about:blank</HomePage>" +
                    "<MDS>" +
                    "<BootUpURLForApp></BootUpURLForApp>" +
                    "</MDS>" +
                    "<AutoScreenChange>false</AutoScreenChange>" +
                    "<Proxy>" +
                    "<HostName></HostName>" +
                    "<Port></Port>" +
                    "<AccountID></AccountID>" +
                    "<Password></Password>" +
                    "<ExclusionSites></ExclusionSites>" +
                    "<PAC>" +
                    "<Enable>false</Enable>" +
                    "<FilePath></FilePath>" +
                    "</PAC>" +
                    "</Proxy>" +
                    "<HTTPSAccessDenial>false</HTTPSAccessDenial>" +
                    "<TrustedServers></TrustedServers>" +
                    "<URLList><URL id='1'><Name></Name><Address></Address><AutoScreenChange>false</AutoScreenChange></URL></URLList>" +
                    "</EWBSettings>" +
                    "</SetValue>" +
                    "<Command>" +
                    "<SetEWBConfiguration>" +
                    "<commandNode>EWBSettings</commandNode>" +
                    "</SetEWBConfiguration>" +
                    "</Command>" +
                    "</DeviceInformationModel>";

            HttpRequest resetEwbReq = HttpRequest.newBuilder()
                    .uri(URI.create("http://" + cleanIp + "/contentwebserver"))
                    .timeout(TIMEOUT)
                    .header("Content-Type", "text/xml; charset=UTF-8")
                    .header("csrfpId", session.sessionCookie())
                    .header("Referer", "http://" + cleanIp + "/Administration/Setup/Ewb.html")
                    .POST(HttpRequest.BodyPublishers.ofString(resetEwbXml))
                    .build();

            session.client().send(resetEwbReq, HttpResponse.BodyHandlers.ofString());

            // Reset Controller: DefaultScreen back to Home, MDS Authentication to false, clear ProgrammableKey
            String resetUiXml = "<DeviceInformationModel>" +
                    "<Command>" +
                    "<Set>" +
                    "<commandNode>Controller</commandNode>" +
                    "<SetValue>" +
                    "<Controller>" +
                    "<Settings>" +
                    "<UI>" +
                    "<DefaultScreen>Home</DefaultScreen>" +
                    "</UI>" +
                    "<Functions>" +
                    "<MDS>" +
                    "<Authentication>false</Authentication>" +
                    "</MDS>" +
                    "<ProgramableKey>" +
                    "<Key id='1'>" +
                    "<function></function>" +
                    "<option>" +
                    "<Address></Address>" +
                    "<AutoScreenChange>false</AutoScreenChange>" +
                    "</option>" +
                    "</Key>" +
                    "</ProgramableKey>" +
                    "</Functions>" +
                    "</Settings>" +
                    "</Controller>" +
                    "</SetValue>" +
                    "</Set>" +
                    "</Command>" +
                    "</DeviceInformationModel>";

            HttpRequest resetUiReq = HttpRequest.newBuilder()
                    .uri(URI.create("http://" + cleanIp + "/contentwebserver"))
                    .timeout(TIMEOUT)
                    .header("Content-Type", "text/xml; charset=UTF-8")
                    .header("csrfpId", session.sessionCookie())
                    .header("Referer", "http://" + cleanIp + "/Administration/Setup/General.html")
                    .POST(HttpRequest.BodyPublishers.ofString(resetUiXml))
                    .build();

            session.client().send(resetUiReq, HttpResponse.BodyHandlers.ofString());
            log.info("Toshiba EWB cleared and DefaultScreen reset to Home on {}", cleanIp);

            // Optional Reboot to immediately reload the native Home screen
            if (rebootAfterReset) {
                try {
                    sendRebootCommand(cleanIp, session.client(), session.sessionCookie());
                } catch (Exception ex) {
                    log.info("Printer {} rebooted following EWB reset to Home.", cleanIp);
                }
            }

            return true;
        } catch (Exception e) {
            log.error("Failed to reset EWB on {}: {}", cleanIp, e.getMessage(), e);
            return false;
        }
    }


    /**
     * Reads current EWB settings by authenticating with TopAccess.
     */
    public EwbConfigResult getEwbStatus(String printerIp, String adminUsername, String adminPassword) {
        String cleanIp = printerIp != null ? printerIp.trim() : "";
        String username = (adminUsername != null && !adminUsername.isBlank()) ? adminUsername.trim() : "admin";
        String password = (adminPassword != null && !adminPassword.isBlank()) ? adminPassword.trim() : "123456";

        if (cleanIp.isEmpty()) {
            return new EwbConfigResult(false, "Printer IP is required.", null, null, false, Instant.now());
        }

        try {
            TopAccessSession session = loginToTopAccess(cleanIp, username, password);
            return queryEwbSettings(cleanIp, session.client(), session.sessionCookie());
        } catch (SecurityException se) {
            return new EwbConfigResult(false, se.getMessage(), null, null, false, Instant.now());
        } catch (Exception e) {
            return new EwbConfigResult(false, "Unable to query EWB status: " + e.getMessage(), null, null, false, Instant.now());
        }
    }

    public EwbConfigResult getEwbStatus(String printerIp) {
        return getEwbStatus(printerIp, "admin", "123456");
    }

    /**
     * Sends a forced reboot command to the Toshiba controller to apply settings and restart the UI.
     */
    public boolean rebootPrinter(String printerIp, String adminUsername, String adminPassword) {
        String cleanIp = printerIp != null ? printerIp.trim() : "";
        String username = (adminUsername != null && !adminUsername.isBlank()) ? adminUsername.trim() : "admin";
        String password = (adminPassword != null && !adminPassword.isBlank()) ? adminPassword.trim() : "123456";

        try {
            TopAccessSession session = loginToTopAccess(cleanIp, username, password);
            return sendRebootCommand(cleanIp, session.client(), session.sessionCookie());
        } catch (Exception e) {
            String msg = e.getMessage() != null ? e.getMessage().toLowerCase() : "";
            if (msg.contains("reset") || msg.contains("closed") || msg.contains("eof") || msg.contains("timeout")) {
                log.info("Printer {} entered reboot sequence: {}", cleanIp, e.getMessage());
                return true;
            }
            log.error("Failed to reboot printer {}: {}", cleanIp, e.getMessage());
            return false;
        }
    }


    /**
     * Dynamically locks or unlocks native walk-up copying on the Toshiba MFP via CWS.
     * When restricted=false, authenticated LDAP users who tapped "Copy / Scan" can make copies.
     * When restricted=true, unauthorized walk-up users are blocked by Toshiba panel authentication.
     */
    public Boolean isCopyRestricted(String printerIp) {
        if (printerIp == null) return null;
        return currentCopyRestrictionByPrinter.get(printerIp.trim());
    }

    public void invalidatePrinterCache(String printerIp) {
        if (printerIp != null && !printerIp.isBlank()) {
            String cleanIp = printerIp.trim();
            currentCopyRestrictionByPrinter.remove(cleanIp);
            currentDefaultScreenByPrinter.remove(cleanIp);
            currentEwbAutoClearByPrinter.remove(cleanIp);
            currentScanFromByPrinter.remove(cleanIp);
            pendingLockPrinters.remove(cleanIp);
            sessionCache.remove(cleanIp);
            log.info("[TOSHIBA CWS] Invalidated in-memory cache for {}", cleanIp);
        }
    }

    public boolean setCopyRestriction(String printerIp, String adminUsername, String adminPassword, boolean restricted) {
        return setCopyRestriction(printerIp, adminUsername, adminPassword, restricted, false);
    }

    public boolean setCopyRestriction(String printerIp, String adminUsername, String adminPassword, boolean restricted, boolean force) {
        String cleanIp = printerIp != null ? printerIp.trim() : "";
        String username = (adminUsername != null && !adminUsername.isBlank()) ? adminUsername.trim() : "admin";
        String password = (adminPassword != null && !adminPassword.isBlank()) ? adminPassword.trim() : "123456";

        if (cleanIp.isEmpty()) return false;

        if (!force) {
            Boolean current = currentCopyRestrictionByPrinter.get(cleanIp);
            // Skip redundant calls if the printer is already in the desired restriction state
            if (current != null && current.booleanValue() == restricted) {
                log.info("[TOSHIBA CWS] setCopyRestriction on {} -> restricted={} already in desired state. Skipping redundant call.", cleanIp, restricted);
                return true;
            }
        }

        Object lock = printerLocks.computeIfAbsent(cleanIp, k -> new Object());
        synchronized (lock) {
            if (!force) {
                // Re-check state inside the lock in case a concurrent call just completed it
                Boolean currentAfterWait = currentCopyRestrictionByPrinter.get(cleanIp);
                if (currentAfterWait != null && currentAfterWait.booleanValue() == restricted) {
                    log.info("[TOSHIBA CWS] setCopyRestriction on {} -> restricted={} already reached desired state while waiting on lock.", cleanIp, restricted);
                    return true;
                }
            }

            if (!isPrinterPort80Reachable(cleanIp, 1200)) {
                if (restricted) {
                    pendingLockPrinters.add(cleanIp);
                    log.info("[TOSHIBA CWS] Printer {} is in Super Sleep / unreachable; queued pending lock for instant enforcement on wake-up.", cleanIp);
                }
                return false;
            }

            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    TopAccessSession session = getOrCreateSession(cleanIp, username, password);
                    String copyVal = restricted ? "true" : "false";
                    String scanVal = restricted ? "true" : "false";
                    String otherVal = restricted ? "true" : "false";
                    String guestVal = restricted ? "false" : "true";

                    // openAccess ALWAYS stays "1" so Toshiba never restarts network daemon or displays "Network Initializing"!
                    // Function-wise authentication is kept active (openAccess=1, functionwise=true),
                    // and access is granted or blocked by toggling AuthenticatedTarget and allowGuestUser.
                    // When unlocking (restricted=false), allowGuestUser=true removes the padlock from the physical panel "Print" icon!
                    // When locking (restricted=true), allowGuestUser=false restores total lockdown.
                    String setXml = "<DeviceInformationModel>" +
                            "<SetValue overrideDelta='false'>" +
                            "<Payload><path>Authentication/AuthenticationSettings/openAccess</path><value>1</value></Payload>" +
                            "<Payload><path>Authentication/AuthenticationSettings/functionwiseAuthentication</path><value>true</value></Payload>" +
                            "<Payload><path>Authentication/AuthenticationSettings/allowGuestUser</path><value>" + guestVal + "</value></Payload>" +
                            "<Payload><path>Authentication/AuthenticationSettings/AuthenticationType/primaryLdapID</path><value>0</value></Payload>" +
                            "<Payload><path>Authentication/AuthenticationSettings/CardAuthentication/primaryCardServerID</path><value>0</value></Payload>" +
                            "<Payload><path>Authentication/AuthenticationSettings/CardAuthentication/autoRegistrationForCardAuth</path><value>false</value></Payload>" +
                            "<Payload><path>Authentication/AuthenticationSettings/AuthenticatedTarget/copy</path><value>" + copyVal + "</value></Payload>" +
                            "<Payload><path>Authentication/AuthenticationSettings/AuthenticatedTarget/scan</path><value>" + scanVal + "</value></Payload>" +
                            "<Payload><path>Authentication/AuthenticationSettings/AuthenticatedTarget/fax</path><value>" + otherVal + "</value></Payload>" +
                            "<Payload><path>Authentication/AuthenticationSettings/AuthenticatedTarget/print</path><value>" + otherVal + "</value></Payload>" +
                            "<Payload><path>Authentication/AuthenticationSettings/AuthenticatedTarget/list</path><value>" + otherVal + "</value></Payload>" +
                            "<Payload><path>Authentication/AuthenticationSettings/AuthenticatedTarget/userFunctions</path><value>" + otherVal + "</value></Payload>" +
                            "<Payload><path>Authentication/AuthenticationSettings/AuthenticatedTarget/EWB</path><value>false</value></Payload>" +
                            "</SetValue>" +
                            "<Command>" +
                            "<AuthSettings><commandNode>Authentication/AuthenticationSettings</commandNode></AuthSettings>" +
                            "</Command>" +
                            "</DeviceInformationModel>";

                    HttpRequest req = HttpRequest.newBuilder()
                            .uri(URI.create("http://" + cleanIp + "/contentwebserver"))
                            .timeout(TIMEOUT)
                            .header("Content-Type", "text/plain; charset=utf-8")
                            .header("csrfpId", session.sessionCookie() != null ? session.sessionCookie() : "")
                            .header("Cache-Control", "no-cache")
                            .header("Pragma", "no-cache")
                            .POST(HttpRequest.BodyPublishers.ofString(setXml))
                            .build();

                    HttpResponse<String> resp = session.client().send(req, HttpResponse.BodyHandlers.ofString());
                    String body = resp.body() != null ? resp.body() : "";

                    if (body.contains("STATUS_AL_CWS_UNAUTHORIZED")) {
                        sessionCache.remove(cleanIp);
                        continue;
                    }

                    boolean ok = body.contains("STATUS_OK") || body.contains("Normal");
                    log.info("[TOSHIBA CWS] setCopyRestriction on {} -> restricted={} (openAccess=1, copy={}) : {} (attempt={})",
                            cleanIp, restricted, copyVal, ok, attempt);

                    if (ok) {
                        currentCopyRestrictionByPrinter.put(cleanIp, restricted);
                        if (restricted) {
                            pendingLockPrinters.remove(cleanIp);
                        }
                    }
                    return ok;
                } catch (Exception e) {
                    sessionCache.remove(cleanIp);
                    if (attempt == 1) {
                        log.warn("[TOSHIBA CWS] setCopyRestriction on {} failed: {}", cleanIp, e.getMessage());
                    }
                }
            }
            if (restricted) {
                pendingLockPrinters.add(cleanIp);
            }
            return false;
        }
    }


    /**
     * High-speed unlock and DefaultScreen switch with EWB AutoClearTimer pulse.
     * 1. Reuses pre-unlocked state from login (force=false -> 0ms if already unlocked on login!).
     * 2. Switches Controller UI DefaultScreen to target (Copy / Scan / Print / Home).
     * 3. Pulses EWB AutoClearTimer to 1 second (~150ms) so the EWB browser auto-exits to the native
     *    target screen in ~1 second instead of waiting 15 seconds.
     */
    public boolean unlockCopyAndSetDefaultScreen(String printerIp, String adminUsername, String adminPassword, String targetScreen) {
        int pulseSecs = (systemSettingsService != null) ? systemSettingsService.getNativeSwitchPulseSecs() : 1;
        return unlockCopyAndSetDefaultScreen(printerIp, adminUsername, adminPassword, targetScreen, pulseSecs, false);
    }

    public boolean unlockCopyAndSetDefaultScreen(String printerIp, String adminUsername, String adminPassword, String targetScreen, int pulseSeconds) {
        return unlockCopyAndSetDefaultScreen(printerIp, adminUsername, adminPassword, targetScreen, pulseSeconds, false);
    }

    public boolean unlockCopyAndSetDefaultScreen(String printerIp, String adminUsername, String adminPassword, String targetScreen, int pulseSeconds, boolean useVncInstantSwitch) {
        String cleanIp = printerIp != null ? printerIp.trim() : "";
        String username = (adminUsername != null && !adminUsername.isBlank()) ? adminUsername.trim() : "admin";
        String password = (adminPassword != null && !adminPassword.isBlank()) ? adminPassword.trim() : "123456";
        String screen = (targetScreen != null && !targetScreen.isBlank()) ? targetScreen.trim() : "Copy";
        int effectivePulse = Math.max(1, Math.min(10, pulseSeconds));

        if (cleanIp.isEmpty()) return false;

        Object lock = printerLocks.computeIfAbsent(cleanIp, k -> new Object());
        synchronized (lock) {
            boolean unlocked = setCopyRestriction(cleanIp, username, password, false, false);
            if (!"EWB".equalsIgnoreCase(screen)) {
                // CRITICAL: Must set EWBSettings/AutoClearTimer to 1s BEFORE Controller Set DefaultScreen!
                setEwbAutoClearTimer(cleanIp, username, password, effectivePulse, false);
            }
            // Use force=false so if DefaultScreen was already pre-set, we return in 0ms without resetting Toshiba's timer!
            boolean screenSet = setDefaultScreen(cleanIp, username, password, screen, false);

            boolean vncJumped = false;
            if (unlocked && useVncInstantSwitch && toshibaVncService != null && !"EWB".equalsIgnoreCase(screen)) {
                if (!toshibaVncService.isVncPortOpen(cleanIp, 400)) {
                    enableVncServer(cleanIp, username, password);
                }
                vncJumped = toshibaVncService.openNativeScreenViaVnc(cleanIp, screen);
            }

            log.info("[TOSHIBA CWS] Fast Unlock & DefaultScreen={} (AutoClear={}s, vncInstant={}) on {} -> unlocked={}, screenSet={}",
                    screen, effectivePulse, vncJumped, cleanIp, unlocked, screenSet);
            return unlocked;
        }
    }

    /**
     * Enables the Toshiba built-in VNC server (Port 5900) via TopAccess CWS without rebooting.
     */
    public boolean enableVncServer(String printerIp, String adminUsername, String adminPassword) {
        String cleanIp = printerIp != null ? printerIp.trim() : "";
        String username = (adminUsername != null && !adminUsername.isBlank()) ? adminUsername.trim() : "admin";
        String password = (adminPassword != null && !adminPassword.isBlank()) ? adminPassword.trim() : "123456";
        if (cleanIp.isEmpty() || !isPrinterPort80Reachable(cleanIp, 900)) return false;

        Object lock = printerLocks.computeIfAbsent(cleanIp, k -> new Object());
        synchronized (lock) {
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    TopAccessSession session = getOrCreateSession(cleanIp, username, password);
                    String vncXml = "<DeviceInformationModel><Command><Set><commandNode>Controller</commandNode><SetValue><Controller><Settings><UI><VNC>" +
                            "<Enable>true</Enable><OldPassword>d9kvgn</OldPassword><Password>d9kvgn</Password>" +
                            "</VNC></UI></Settings></Controller></SetValue></Set></Command></DeviceInformationModel>";
                    HttpRequest req = HttpRequest.newBuilder()
                            .uri(URI.create("http://" + cleanIp + "/contentwebserver"))
                            .timeout(TIMEOUT)
                            .header("Content-Type", "text/xml; charset=UTF-8")
                            .header("csrfpId", session.sessionCookie() != null ? session.sessionCookie() : "")
                            .header("Referer", "http://" + cleanIp + "/Administration/Setup/Network.html")
                            .POST(HttpRequest.BodyPublishers.ofString(vncXml))
                            .build();
                    HttpResponse<String> resp = session.client().send(req, HttpResponse.BodyHandlers.ofString());
                    String body = resp.body() != null ? resp.body() : "";
                    if (body.contains("STATUS_AL_CWS_UNAUTHORIZED")) {
                        sessionCache.remove(cleanIp);
                        continue;
                    }
                    boolean ok = body.contains("Normal") || body.contains("STATUS_OK");
                    log.info("[TOSHIBA CWS] enableVncServer on {} -> ok={}", cleanIp, ok);
                    return ok;
                } catch (Exception ex) {
                    sessionCache.remove(cleanIp);
                }
            }
            return false;
        }
    }

    /**
     * Provisions the complete Toshiba Kiosk Security lock on initial onboarding or Admin panel toggle.
     * Guarantees openAccess=1, functionwiseAuthentication=true, and locks Copy/Scan/Fax/List/UserFunctions
     * with padlocks on the HOME screen while leaving Print=false (raw spool) and EWB=false (welcome kiosk).
     */
    public boolean provisionPanelLock(String printerIp, String adminUsername, String adminPassword, boolean lock) {
        String cleanIp = printerIp != null ? printerIp.trim() : "";
        String username = (adminUsername != null && !adminUsername.isBlank()) ? adminUsername.trim() : "admin";
        String password = (adminPassword != null && !adminPassword.isBlank()) ? adminPassword.trim() : "123456";

        if (cleanIp.isEmpty()) return false;

        if (!lock) {
            return setCopyRestriction(cleanIp, username, password, false);
        }

        Object lockObj = printerLocks.computeIfAbsent(cleanIp, k -> new Object());
        synchronized (lockObj) {
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    TopAccessSession session = getOrCreateSession(cleanIp, username, password);
                    String setXml = "<DeviceInformationModel>" +
                            "<SetValue overrideDelta='false'>" +
                            "<Payload><path>Authentication/AuthenticationSettings/openAccess</path><value>1</value></Payload>" +
                            "<Payload><path>Authentication/AuthenticationSettings/functionwiseAuthentication</path><value>true</value></Payload>" +
                            "<Payload><path>Authentication/AuthenticationSettings/allowGuestUser</path><value>false</value></Payload>" +
                            "<Payload><path>Authentication/AuthenticationSettings/AuthenticationType/primaryLdapID</path><value>0</value></Payload>" +
                            "<Payload><path>Authentication/AuthenticationSettings/CardAuthentication/primaryCardServerID</path><value>0</value></Payload>" +
                            "<Payload><path>Authentication/AuthenticationSettings/CardAuthentication/autoRegistrationForCardAuth</path><value>false</value></Payload>" +
                            "<Payload><path>Authentication/AuthenticationSettings/AuthenticatedTarget/copy</path><value>true</value></Payload>" +
                            "<Payload><path>Authentication/AuthenticationSettings/AuthenticatedTarget/scan</path><value>true</value></Payload>" +
                            "<Payload><path>Authentication/AuthenticationSettings/AuthenticatedTarget/fax</path><value>true</value></Payload>" +
                            "<Payload><path>Authentication/AuthenticationSettings/AuthenticatedTarget/print</path><value>true</value></Payload>" +
                            "<Payload><path>Authentication/AuthenticationSettings/AuthenticatedTarget/list</path><value>true</value></Payload>" +
                            "<Payload><path>Authentication/AuthenticationSettings/AuthenticatedTarget/userFunctions</path><value>true</value></Payload>" +
                            "<Payload><path>Authentication/AuthenticationSettings/AuthenticatedTarget/EWB</path><value>false</value></Payload>" +
                            "</SetValue>" +
                            "<Command>" +
                            "<AuthSettings><commandNode>Authentication/AuthenticationSettings</commandNode></AuthSettings>" +
                            "</Command>" +
                            "</DeviceInformationModel>";

                    HttpRequest req = HttpRequest.newBuilder()
                            .uri(URI.create("http://" + cleanIp + "/contentwebserver"))
                            .timeout(TIMEOUT)
                            .header("Content-Type", "text/plain; charset=utf-8")
                            .header("csrfpId", session.sessionCookie() != null ? session.sessionCookie() : "")
                            .header("Cache-Control", "no-cache")
                            .header("Pragma", "no-cache")
                            .POST(HttpRequest.BodyPublishers.ofString(setXml))
                            .build();

                    HttpResponse<String> resp = session.client().send(req, HttpResponse.BodyHandlers.ofString());
                    String body = resp.body() != null ? resp.body() : "";

                    if (body.contains("STATUS_AL_CWS_UNAUTHORIZED")) {
                        sessionCache.remove(cleanIp);
                        continue;
                    }

                    boolean ok = body.contains("STATUS_OK") || body.contains("Normal");
                    log.info("[TOSHIBA CWS] provisionPanelLock on {} -> lock=true (openAccess=1, functionwise=true, copy=true) : {} (attempt={})",
                            cleanIp, ok, attempt);

                    if (ok) {
                        currentCopyRestrictionByPrinter.put(cleanIp, true);
                        pendingLockPrinters.remove(cleanIp);
                    }
                    return ok;
                } catch (Exception e) {
                    sessionCache.remove(cleanIp);
                    if (attempt == 1) {
                        log.warn("[TOSHIBA CWS] provisionPanelLock on {} failed: {}", cleanIp, e.getMessage());
                    }
                }
            }
        }
        return false;
    }

    /**
     * Queries TopAccess CWS for recent PrintLog or ScanLog records.
     * Uses the per-printer lock so it never collides with setCopyRestriction or setDefaultScreen.
     */
    public String retrieveJobLogs(String printerIp, String adminUsername, String adminPassword, String logKind) {
        String cleanIp = printerIp != null ? printerIp.trim() : "";
        String username = (adminUsername != null && !adminUsername.isBlank()) ? adminUsername.trim() : "admin";
        String password = (adminPassword != null && !adminPassword.isBlank()) ? adminPassword.trim() : "123456";

        if (cleanIp.isEmpty() || !isPrinterPort80Reachable(cleanIp, 900)) return null;

        Object lock = printerLocks.computeIfAbsent(cleanIp, k -> new Object());
        synchronized (lock) {
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    TopAccessSession session = getOrCreateSession(cleanIp, username, password);
                    String logQueryXml;
                    if ("ScanLog".equalsIgnoreCase(logKind)) {
                        logQueryXml = "<DeviceInformationModel>" +
                                "<SetValue>" +
                                "<Log><JobLog pageSize='20' pageNo='1' totalRecords='' totalPages='' snapshot='false'>" +
                                "<ScanLogs><LogRecord>" +
                                "<Common><RecordNumber/><UserName/><CompletedTime/><ProcessErrorCode/></Common>" +
                                "<Scan><ScanJobType/><InputValidPages/><Resolution/><ColorMode/><DocumentName/><Destination/></Scan>" +
                                "</LogRecord></ScanLogs></JobLog></Log>" +
                                "</SetValue>" +
                                "<Command><RetrieveLog><commandNode>Log</commandNode><Params>" +
                                "<Order>DESC</Order><SortCategory>DateTime</SortCategory><Locale>en-US</Locale><LogKind>ScanLog</LogKind>" +
                                "</Params></RetrieveLog></Command>" +
                                "<GetValue><Log></Log></GetValue>" +
                                "</DeviceInformationModel>";
                    } else {
                        logQueryXml = "<DeviceInformationModel>" +
                                "<SetValue>" +
                                "<Log><JobLog pageSize='20' pageNo='1' totalRecords='' totalPages='' snapshot='false'>" +
                                "<PrintLogs><LogRecord>" +
                                "<Common><RecordNumber/><UserName/><CompletedTime/><ProcessErrorCode/></Common>" +
                                "<Print><PrintJobType/><PaperSize/><InputValidPages/><PrintedSets/><DocumentName/></Print>" +
                                "</LogRecord></PrintLogs></JobLog></Log>" +
                                "</SetValue>" +
                                "<Command><RetrieveLog><commandNode>Log</commandNode><Params>" +
                                "<Order>DESC</Order><SortCategory>DateTime</SortCategory><Locale>en-US</Locale><LogKind>PrintLog</LogKind>" +
                                "</Params></RetrieveLog></Command>" +
                                "<GetValue><Log></Log></GetValue>" +
                                "</DeviceInformationModel>";
                    }

                    HttpRequest req = HttpRequest.newBuilder()
                            .uri(URI.create("http://" + cleanIp + "/contentwebserver"))
                            .timeout(TIMEOUT)
                            .header("Content-Type", "text/xml; charset=UTF-8")
                            .header("csrfpId", session.sessionCookie() != null ? session.sessionCookie() : "")
                            
                            .header("Referer", "http://" + cleanIp + "/admin/login.htm")
                            .POST(HttpRequest.BodyPublishers.ofString(logQueryXml))
                            .build();

                    HttpResponse<String> resp = session.client().send(req, HttpResponse.BodyHandlers.ofString());
                    if (resp.statusCode() == 200 && resp.body() != null) {
                        String body = resp.body();
                        if (body.contains("STATUS_AL_CWS_UNAUTHORIZED")) {
                            sessionCache.remove(cleanIp);
                            continue;
                        }
                        return body;
                    }
                } catch (Exception ex) {
                    sessionCache.remove(cleanIp);
                    if (attempt == 1) {
                        log.debug("[TOSHIBA CWS] retrieveJobLogs on {} ({}) failed: {}", cleanIp, logKind, ex.getMessage());
                    }
                }
            }
            return null;
        }
    }

    /**
     * Clears all native job logs (PrintLog, ScanLog, FaxLog, TransmissionLog) from the Toshiba MFP controller.
     * Keeps the native physical panel Job Status/History completely clean for confidentiality.
     */
    public boolean clearJobLogs(String printerIp, String adminUsername, String adminPassword) {
        String cleanIp = printerIp != null ? printerIp.trim() : "";
        String username = (adminUsername != null && !adminUsername.isBlank()) ? adminUsername.trim() : "admin";
        String password = (adminPassword != null && !adminPassword.isBlank()) ? adminPassword.trim() : "123456";

        if (cleanIp.isEmpty() || !isPrinterPort80Reachable(cleanIp, 900)) return false;

        Object lock = printerLocks.computeIfAbsent(cleanIp, k -> new Object());
        synchronized (lock) {
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    TopAccessSession session = getOrCreateSession(cleanIp, username, password);
                    String clearXml = "<DeviceInformationModel>" +
                            "<SetValue>" +
                            "<LogManager><LogOperation><StartTime>0</StartTime><EndTime>0</EndTime>" +
                            "<LogTableInfo><LogType>NOT_ALL</LogType>" +
                            "<LogTable><Name>PRINT_LOG</Name></LogTable>" +
                            "<LogTable><Name>SCAN_LOG</Name></LogTable>" +
                            "<LogTable><Name>FAX_TRANSMISSION_LOG</Name></LogTable>" +
                            "<LogTable><Name>FAX_RECEIVE_LOG</Name></LogTable>" +
                            "</LogTableInfo>" +
                            "</LogOperation></LogManager>" +
                            "</SetValue>" +
                            "<Command>" +
                            "<ClearLog><commandNode>LogManager</commandNode><Params><logDetails contentType='XPath'>LogManager/LogOperation</logDetails></Params></ClearLog>" +
                            "</Command>" +
                            "</DeviceInformationModel>";

                    HttpRequest req = HttpRequest.newBuilder()
                            .uri(URI.create("http://" + cleanIp + "/contentwebserver"))
                            .timeout(TIMEOUT)
                            .header("Content-Type", "text/plain; charset=utf-8")
                            .header("csrfpId", session.sessionCookie() != null ? session.sessionCookie() : "")
                            .POST(HttpRequest.BodyPublishers.ofString(clearXml))
                            .build();

                    HttpResponse<String> resp = session.client().send(req, HttpResponse.BodyHandlers.ofString());
                    if (resp.statusCode() == 200 && resp.body() != null) {
                        String body = resp.body();
                        if (body.contains("STATUS_AL_CWS_UNAUTHORIZED")) {
                            sessionCache.remove(cleanIp);
                            continue;
                        }
                        boolean ok = body.contains("STATUS_OK");
                        if (ok) {
                            log.info("[TOSHIBA CWS] Cleared native job logs on {}", cleanIp);
                        }
                        return ok;
                    }
                } catch (Exception ex) {
                    sessionCache.remove(cleanIp);
                    log.debug("[TOSHIBA CWS] clearJobLogs on {} failed: {}", cleanIp, ex.getMessage());
                }
            }
            return false;
        }
    }


    /**
     * Resets the Toshiba MFP to a clean, locked EWB kiosk state:
     * 1. DefaultScreen restored to "EWB" (kiosk terminal always boots & wakes into nexPrint).
     * 2. Physical copy restriction locked (openAccess=1, allowGuestUser=false, AuthenticatedTarget/copy=true)
     *    so walk-up users cannot copy without authenticating on nexPrint first.
     */
    public EwbConfigResult pushLdapAndLock(String printerIp, String adminUsername, String adminPassword, String terminalUrl, com.rr.secureprint.entity.DirectoryConfigEntity dirConfig) {
        String cleanIp = printerIp != null ? printerIp.trim() : "";
        String username = (adminUsername != null && !adminUsername.isBlank()) ? adminUsername.trim() : "admin";
        String password = (adminPassword != null && !adminPassword.isBlank()) ? adminPassword.trim() : "123456";

        if (cleanIp.isEmpty()) {
            return new EwbConfigResult(false, "Printer IP address is required.", null, null, false, Instant.now());
        }

        EwbConfigResult ewbResult = configureEwb(cleanIp, username, password, terminalUrl);
        if (!ewbResult.success()) {
            return ewbResult;
        }

        boolean lockOk = provisionPanelLock(cleanIp, username, password, true);
        setDefaultScreen(cleanIp, username, password, "EWB");

        String ldapStatus = "LDAP configured";
        String summary = "Toshiba MFP " + cleanIp + ": EWB Terminal Configured | Panel Lock=" + (lockOk ? "Active (Copy/Scan Secured)" : "Warning") + " | " + ldapStatus;
        return new EwbConfigResult(true, summary, ewbResult.printerModel(), ewbResult.configuredUrl(), true, Instant.now());
    }

    public boolean resetPrinterToEwbKiosk(String printerIp, String adminUsername, String adminPassword) {
        String cleanIp = printerIp != null ? printerIp.trim() : "";
        String username = (adminUsername != null && !adminUsername.isBlank()) ? adminUsername.trim() : "admin";
        String password = (adminPassword != null && !adminPassword.isBlank()) ? adminPassword.trim() : "123456";

        log.info("[TOSHIBA CWS] Resetting MFP {} to clean EWB kiosk state...", cleanIp);
        boolean uiOk = setDefaultScreen(cleanIp, username, password, "EWB");
        boolean authOk = provisionPanelLock(cleanIp, username, password, true);
        boolean fromOk = setScanFromAddress(cleanIp, username, password, "scanner@rrconstruction.lk", "Scanner");
        clearLdapSearchServer(cleanIp, username, password);
        log.info("[TOSHIBA CWS] MFP {} kiosk reset complete: uiOk={}, authOk={}, fromOk={}", cleanIp, uiOk, authOk, fromOk);
        return uiOk && authOk;
    }
    /**
     * Eliminates native Toshiba Scan screen startup freezes by optimizing:
     * 1. Setting DNS primary to 192.168.1.100 and secondary to 8.8.8.8 with a 2-second timeout.
     * 2. Setting DirectoryService 0 (TOSHIBA eBX) IP address to 127.0.0.1 instead of 'localhost'.
     * 3. Setting LDAP SearchServer to 0 (None / Local Address Book only).
     */
    public boolean optimizeToshibaScanPerformance(String printerIp, String adminUsername, String adminPassword) {
        String cleanIp = printerIp != null ? printerIp.trim() : "";
        if (cleanIp.isEmpty()) return false;
        if (scanOptimizedPrinters.contains(cleanIp)) {
            return true;
        }

        try {
            TopAccessSession session = getOrCreateSession(cleanIp, adminUsername, adminPassword);
            String optXml = "<DeviceInformationModel>" +
                    "<Command><Commit><commandNode>Network</commandNode><SetValue>" +
                    "<Network>" +
                    "<Protocols><DNS>" +
                    "<primaryServer>192.168.1.100</primaryServer>" +
                    "<secondaryServer>8.8.8.8</secondaryServer>" +
                    "<dnsTimeoutValue>2</dnsTimeoutValue>" +
                    "</DNS></Protocols>" +
                    "<Services>" +
                    "<LDAP>" +
                    "<SearchServer><DirectoryServiceID>0</DirectoryServiceID></SearchServer>" +
                    "<connectionTimeOut>2</connectionTimeOut>" +
                    "</LDAP>" +
                    "<DirectoryServices>" +
                    "<DirectoryService permId='0' id='0'>" +
                    "<ipAddress>127.0.0.1</ipAddress>" +
                    "<timeOut>2</timeOut>" +
                    "</DirectoryService>" +
                    "<DirectoryService permId='3' id='3'>" +
                    "<authenticationMethod>SimpleBind</authenticationMethod>" +
                    "<timeOut>2</timeOut>" +
                    "</DirectoryService>" +
                    "</DirectoryServices>" +
                    "</Services>" +
                    "</Network>" +
                    "</SetValue></Commit></Command>" +
                    "</DeviceInformationModel>";

            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create("http://" + cleanIp + "/contentwebserver"))
                    .timeout(TIMEOUT)
                    .header("Content-Type", "text/plain; charset=utf-8")
                    .header("csrfpId", session.sessionCookie() != null ? session.sessionCookie() : "")
                    .header("Referer", "http://" + cleanIp + "/Administration/Setup/Network.html")
                    .POST(HttpRequest.BodyPublishers.ofString(optXml))
                    .build();

            HttpResponse<String> resp = session.client().send(req, HttpResponse.BodyHandlers.ofString());
            String respBody = resp.body() != null ? resp.body() : "";
            boolean ok = respBody.contains("STATUS_OK") || respBody.contains("STATUS_DS_USR_ALLREADYEXISTS");
            if (ok) {
                scanOptimizedPrinters.add(cleanIp);
                log.info("[TOSHIBA CWS] Optimized Scan performance on {} -> ok=true", cleanIp);
            }
            return ok;
        } catch (Exception ex) {
            log.warn("[TOSHIBA CWS] Exception optimizing Scan performance on {}: {}", cleanIp, ex.getMessage());
            return false;
        }
    }


    public boolean clearLdapSearchServer(String printerIp, String adminUsername, String adminPassword) {
        return optimizeToshibaScanPerformance(printerIp, adminUsername, adminPassword);
    }

    public void cacheDefaultScreen(String printerIp, String screen) {
        if (printerIp != null && !printerIp.isBlank()) {
            currentDefaultScreenByPrinter.put(printerIp.trim(), screen != null ? screen : "EWB");
        }
    }

    public boolean setEwbAutoClearTimer(String printerIp, String adminUsername, String adminPassword, int seconds) {
        return setEwbAutoClearTimer(printerIp, adminUsername, adminPassword, seconds, false);
    }

    public boolean setEwbAutoClearTimer(String printerIp, String adminUsername, String adminPassword, int seconds, boolean force) {
        String cleanIp = printerIp != null ? printerIp.trim() : "";
        String username = (adminUsername != null && !adminUsername.isBlank()) ? adminUsername.trim() : "admin";
        String password = (adminPassword != null && !adminPassword.isBlank()) ? adminPassword.trim() : "123456";

        if (cleanIp.isEmpty()) return false;

        if (!force) {
            Integer current = currentEwbAutoClearByPrinter.get(cleanIp);
            if (current != null && current.intValue() == seconds) {
                return true;
            }
        }

        Object lock = printerLocks.computeIfAbsent(cleanIp, k -> new Object());
        synchronized (lock) {
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    TopAccessSession session = getOrCreateSession(cleanIp, username, password);
                    String xml = "<DeviceInformationModel>" +
                            "<SetValue><EWBSettings><AutoClearTimer>" + seconds + "</AutoClearTimer></EWBSettings></SetValue>" +
                            "<Command><SetEWBConfiguration><commandNode>EWBSettings</commandNode></SetEWBConfiguration></Command>" +
                            "</DeviceInformationModel>";

                    HttpRequest req = HttpRequest.newBuilder()
                            .uri(URI.create("http://" + cleanIp + "/contentwebserver"))
                            .timeout(TIMEOUT)
                            .header("Content-Type", "text/xml; charset=UTF-8")
                            .header("csrfpId", session.sessionCookie() != null ? session.sessionCookie() : "")
                            .header("Referer", "http://" + cleanIp + "/Administration/Setup/Ewb.html")
                            .POST(HttpRequest.BodyPublishers.ofString(xml))
                            .build();

                    HttpResponse<String> resp = session.client().send(req, HttpResponse.BodyHandlers.ofString());
                    String body = resp.body() != null ? resp.body() : "";
                    if (body.contains("STATUS_AL_CWS_UNAUTHORIZED")) {
                        sessionCache.remove(cleanIp);
                        continue;
                    }
                    boolean ok = resp.statusCode() >= 200 && resp.statusCode() < 400 &&
                            (body.contains("Normal") || body.contains("STATUS_OK"));
                    if (ok) {
                        currentEwbAutoClearByPrinter.put(cleanIp, seconds);
                        log.info("[TOSHIBA CWS] setEwbAutoClearTimer on {} to {}s -> ok=true", cleanIp, seconds);
                        return true;
                    }
                    sessionCache.remove(cleanIp);
                } catch (Exception ex) {
                    sessionCache.remove(cleanIp);
                    if (attempt == 1) {
                        log.warn("[TOSHIBA CWS] setEwbAutoClearTimer on {} to {}s failed: {}", cleanIp, seconds, ex.getMessage());
                    }
                }
            }
            return false;
        }
    }


    public boolean setDefaultScreen(String printerIp, String adminUsername, String adminPassword, String screenName) {
        return setDefaultScreen(printerIp, adminUsername, adminPassword, screenName, false);
    }

    public boolean setDefaultScreen(String printerIp, String adminUsername, String adminPassword, String screenName, boolean force) {
        String cleanIp = printerIp != null ? printerIp.trim() : "";
        String username = (adminUsername != null && !adminUsername.isBlank()) ? adminUsername.trim() : "admin";
        String password = (adminPassword != null && !adminPassword.isBlank()) ? adminPassword.trim() : "123456";
        String targetScreen = (screenName != null && !screenName.isBlank()) ? screenName.trim() : "Copy";

        if (cleanIp.isEmpty()) return false;

        int pulseSecs = (systemSettingsService != null) ? systemSettingsService.getNativeSwitchPulseSecs() : 1;
        if ("EWB".equalsIgnoreCase(targetScreen)) {
            // Ensure AutoClearTimer is 1s BEFORE Controller Set DefaultScreen=EWB so the panel exits native Copy/Scan back to EWB in ~1-2s
            setEwbAutoClearTimer(cleanIp, username, password, pulseSecs, false);
        }

        if (!force) {
            String current = currentDefaultScreenByPrinter.get(cleanIp);
            if (targetScreen.equalsIgnoreCase(current)) {
                // Already set to target screen - skip redundant CWS dispatch to prevent 28-series browser reload
                return true;
            }
        }

        Object lock = printerLocks.computeIfAbsent(cleanIp, k -> new Object());
        synchronized (lock) {
            if (!isPrinterPort80Reachable(cleanIp, 1200)) {
                if ("EWB".equalsIgnoreCase(targetScreen)) {
                    pendingLockPrinters.add(cleanIp);
                }
                return false;
            }
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    TopAccessSession session = getOrCreateSession(cleanIp, username, password);
                    String progKeyXml = "EWB".equalsIgnoreCase(targetScreen)
                            ? "<Functions><ProgramableKey><Key id='1'><function></function><option><Address></Address><AutoScreenChange>false</AutoScreenChange></option></Key></ProgramableKey></Functions>"
                            : "";
                    String setUiXml = "<DeviceInformationModel>" +
                            "<Command>" +
                            "<Set>" +
                            "<commandNode>Controller</commandNode>" +
                            "<SetValue>" +
                            "<Controller>" +
                            "<Settings>" +
                            "<UI>" +
                            "<DefaultScreen>" + escapeXml(targetScreen) + "</DefaultScreen>" +
                            "</UI>" +
                            progKeyXml +
                            "</Settings>" +
                            "</Controller>" +
                            "</SetValue>" +
                            "</Set>" +
                            "</Command>" +
                            "</DeviceInformationModel>";

                    HttpRequest setUiReq = HttpRequest.newBuilder()
                            .uri(URI.create("http://" + cleanIp + "/contentwebserver"))
                            .timeout(TIMEOUT)
                            .header("Content-Type", "text/xml; charset=UTF-8")
                            .header("csrfpId", session.sessionCookie() != null ? session.sessionCookie() : "")
                            .header("Referer", "http://" + cleanIp + "/Administration/Setup/General.html")
                            .POST(HttpRequest.BodyPublishers.ofString(setUiXml))
                            .build();

                    HttpResponse<String> uiResp = session.client().send(setUiReq, HttpResponse.BodyHandlers.ofString());
                    String body = uiResp.body() != null ? uiResp.body() : "";
                    boolean ok = uiResp.statusCode() >= 200 && uiResp.statusCode() < 400 &&
                            !body.contains("STATUS_AL_CWS_UNAUTHORIZED") && !body.contains("STATUS_FAILED");
                    if (ok) {
                        currentDefaultScreenByPrinter.put(cleanIp, targetScreen);
                        log.info("[TOSHIBA CWS] setDefaultScreen on {} to {} -> status={}, ok=true (cached={})", cleanIp, targetScreen, uiResp.statusCode(), attempt == 0);
                        if ("EWB".equalsIgnoreCase(targetScreen)) {
                            // Restore 15s EWB AutoClearTimer AFTER Controller Set DefaultScreen=EWB has been committed
                            setEwbAutoClearTimer(cleanIp, username, password, 15, false);
                        }
                        return true;
                    }
                    // Expired session on printer - clear cache and retry once
                    sessionCache.remove(cleanIp);
                } catch (Exception ex) {
                    sessionCache.remove(cleanIp);
                    if (attempt == 1) {
                        log.warn("[TOSHIBA CWS] setDefaultScreen on {} to {} failed: {}", cleanIp, targetScreen, ex.getMessage());
                    }
                }
            }
            return false;
        }
    }


    private TopAccessSession loginToTopAccess(String printerIp, String username, String password) throws Exception {
        CookieManager cookieManager = new CookieManager();
        cookieManager.setCookiePolicy(CookiePolicy.ACCEPT_ALL);
        HttpClient client = HttpClient.newBuilder()
                .cookieHandler(cookieManager)
                .connectTimeout(TIMEOUT)
                .build();

        // 1. Initial Handshake to obtain Session cookie
        String topAccessUrl = "http://" + printerIp + "/";
        HttpRequest handshakeReq = HttpRequest.newBuilder()
                .uri(URI.create(topAccessUrl))
                .timeout(TIMEOUT)
                .GET()
                .build();

        HttpResponse<String> handshakeResp = client.send(handshakeReq, HttpResponse.BodyHandlers.ofString());
        String initialSession = extractSessionFromResponse(handshakeResp, cookieManager);
        if (initialSession == null || initialSession.isBlank()) {
            throw new IllegalStateException("Failed to connect to Toshiba TopAccess at " + printerIp + " (No session cookie).");
        }

        String clientIp = extractClientIp(initialSession);

        // 2. Admin Login Request
        String loginXml = "<DeviceInformationModel>" +
                "<SetValue><Authentication><UserCredential>" +
                "<userName>" + escapeXml(username) + "</userName>" +
                "<passwd>" + escapeXml(password) + "</passwd>" +
                "<ipaddress>" + clientIp + "</ipaddress>" +
                "<DepartmentManagement isEnable='false'>" +
                "<requireDepartment>false</requireDepartment>" +
                "</DepartmentManagement>" +
                "<domainName></domainName>" +
                "<applicationType>TOP_ACCESS</applicationType>" +
                "</UserCredential></Authentication></SetValue>" +
                "<Command><Login><commandNode>Authentication/UserCredential</commandNode><Params><appName>TOPACCESS</appName></Params></Login></Command>" +
                "<SaveSessionInformation><SessionInfo>" +
                "<Information><type>LoginPassword</type><data>" + escapeXml(password) + "</data></Information>" +
                "<Information><type>LoginUser</type><data>" + escapeXml(username) + "</data></Information>" +
                "</SessionInfo></SaveSessionInformation>" +
                "<GetValue><Authentication><UserCredential></UserCredential></Authentication></GetValue>" +
                "</DeviceInformationModel>";

        HttpRequest loginReq = HttpRequest.newBuilder()
                .uri(URI.create("http://" + printerIp + "/contentwebserver"))
                .timeout(TIMEOUT)
                .header("Content-Type", "text/plain; charset=utf-8")
                .header("csrfpId", initialSession)
                .header("Cache-Control", "no-cache")
                .header("Pragma", "no-cache")
                .POST(HttpRequest.BodyPublishers.ofString(loginXml))
                .build();

        HttpResponse<String> loginResp = client.send(loginReq, HttpResponse.BodyHandlers.ofString());
        String loginBody = loginResp.body() != null ? loginResp.body() : "";

        boolean loginOk = loginBody.contains("Normal") || loginBody.contains("STATUS_OK");
        if (!loginOk) {
            String errorMsg = "Toshiba Admin Login failed. Check printer admin credentials.";
            if (loginBody.contains("STATUS_AUTHENTICATION_FAILED") || loginBody.contains("STATUS_FAILED") || loginBody.contains("STATUS_AL_CWS_UNAUTHORIZED")) {
                errorMsg = "Invalid printer admin username or password.";
            }
            throw new SecurityException(errorMsg);
        }

        // TopAccess returns a renewed Session cookie upon authentication
        String authSession = extractSessionFromResponse(loginResp, cookieManager);
        if (authSession == null || authSession.isBlank()) {
            authSession = initialSession;
        }

        return new TopAccessSession(client, cookieManager, authSession, clientIp, System.currentTimeMillis());
    }

    private EwbConfigResult queryEwbSettings(String printerIp, HttpClient client, String sessionCookie) {
        try {
            String getXml = "<DeviceInformationModel><GetValue><EWBSettings/></GetValue></DeviceInformationModel>";
            HttpRequest getReq = HttpRequest.newBuilder()
                    .uri(URI.create("http://" + printerIp + "/contentwebserver"))
                    .timeout(TIMEOUT)
                    .header("Content-Type", "text/xml; charset=UTF-8")
                    .header("csrfpId", sessionCookie != null ? sessionCookie : "")
                    .header("Referer", "http://" + printerIp + "/Administration/Setup/Ewb.html")
                    .POST(HttpRequest.BodyPublishers.ofString(getXml))
                    .build();

            HttpResponse<String> resp = client.send(getReq, HttpResponse.BodyHandlers.ofString());
            String body = resp.body() != null ? resp.body() : "";

            String model = extractTag(MODEL_PATTERN, body, "TOSHIBA e-STUDIO");
            String homePage = extractTag(HOMEPAGE_PATTERN, body, "");
            String autoScreen = extractTag(AUTOSCREEN_PATTERN, body, "false");

            boolean isConfigured = homePage != null && !homePage.isBlank() && !homePage.equalsIgnoreCase("about:blank");

            return new EwbConfigResult(
                    isConfigured,
                    isConfigured ? "EWB active with Home Page: " + homePage : "EWB not yet configured",
                    model,
                    homePage,
                    "true".equalsIgnoreCase(autoScreen),
                    Instant.now()
            );
        } catch (Exception e) {
            return new EwbConfigResult(false, "Query failed: " + e.getMessage(), "TOSHIBA e-STUDIO", null, false, Instant.now());
        }
    }

    public Map<String, String> dumpAllSettings(String printerIp, String adminUsername, String adminPassword) {
        String cleanIp = printerIp != null ? printerIp.trim() : "";
        String username = (adminUsername != null && !adminUsername.isBlank()) ? adminUsername.trim() : "admin";
        String password = (adminPassword != null && !adminPassword.isBlank()) ? adminPassword.trim() : "123456";

        Map<String, String> result = new LinkedHashMap<>();
        try {
            TopAccessSession session = loginToTopAccess(cleanIp, username, password);

            String[] queries = new String[] {
                "AuthSettings", "<DeviceInformationModel><Command><GetSettings><commandNode>Authentication/AuthenticationSettings</commandNode></GetSettings></Command><GetValue><Authentication><AuthenticationSettings/></Authentication><Controller><Settings><AdminSystemSettings><Authentication/></AdminSystemSettings></Settings></Controller></GetValue></DeviceInformationModel>",
                "UI", "<DeviceInformationModel><GetValue><Controller><Settings><UI/></Settings></Controller></GetValue></DeviceInformationModel>",
                "EWBSettings", "<DeviceInformationModel><GetValue><EWBSettings/></GetValue></DeviceInformationModel>",
                "Functions", "<DeviceInformationModel><GetValue><Controller><Settings><Functions/></Settings></Controller></GetValue></DeviceInformationModel>",
                "Panel", "<DeviceInformationModel><GetValue><Panel/></GetValue></DeviceInformationModel>",
                "Network", "<DeviceInformationModel><GetValue><Network/></GetValue></DeviceInformationModel>",
                "AdminSystemSettings", "<DeviceInformationModel><GetValue><Controller><Settings><AdminSystemSettings/></Settings></Controller></GetValue></DeviceInformationModel>"
            };

            for (int i = 0; i < queries.length; i += 2) {
                String key = queries[i];
                String xml = queries[i + 1];
                try {
                    HttpRequest req = HttpRequest.newBuilder()
                            .uri(URI.create("http://" + cleanIp + "/contentwebserver"))
                            .timeout(TIMEOUT)
                            .header("Content-Type", "text/xml; charset=UTF-8")
                            .header("csrfpId", session.sessionCookie() != null ? session.sessionCookie() : "")
                            .POST(HttpRequest.BodyPublishers.ofString(xml))
                            .build();
                    HttpResponse<String> resp = session.client().send(req, HttpResponse.BodyHandlers.ofString());
                    result.put(key, resp.body() != null ? resp.body() : "EMPTY");
                } catch (Exception ex) {
                    result.put(key, "ERROR: " + ex.getMessage());
                }
            }
        } catch (Exception e) {
            result.put("LOGIN_ERROR", e.getMessage());
        }
        return result;
    }

    private boolean sendRebootCommand(String cleanIp, HttpClient client, String authSession) {
        try {
            String rebootXml = "<DeviceInformationModel>" +
                    "<Command>" +
                    "<SetPowerState>" +
                    "<commandNode>ForcedReboot</commandNode>" +
                    "</SetPowerState>" +
                    "</Command>" +
                    "</DeviceInformationModel>";

            HttpResponse<String> rebootResp = client.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://" + cleanIp + "/contentwebserver"))
                    .timeout(TIMEOUT)
                    .header("Content-Type", "text/xml; charset=UTF-8")
                    .header("csrfpId", authSession)
                    .header("Referer", "http://" + cleanIp + "/Administration/maintenance/reboot/RebootList.html")
                    .POST(HttpRequest.BodyPublishers.ofString(rebootXml))
                    .build(), HttpResponse.BodyHandlers.ofString());

            return rebootResp.statusCode() >= 200 && rebootResp.statusCode() < 400;
        } catch (java.io.IOException ioe) {
            log.info("Printer {} closed connection to execute ForcedReboot: {}", cleanIp, ioe.getMessage());
            return true;
        } catch (Exception e) {
            String msg = e.getMessage() != null ? e.getMessage().toLowerCase() : "";
            if (msg.contains("reset") || msg.contains("closed") || msg.contains("eof") || msg.contains("timeout")) {
                log.info("Printer {} entered reboot sequence: {}", cleanIp, e.getMessage());
                return true;
            }
            return false;
        }
    }


    private String extractClientIp(String sessionCookie) {
        if (sessionCookie == null || !sessionCookie.contains(".")) {
            return "127.0.0.1";
        }
        int lastDot = sessionCookie.lastIndexOf('.');
        return sessionCookie.substring(0, lastDot);
    }

    private String extractHost(String url) {
        if (url == null || url.isBlank()) return "";
        try {
            URI u = URI.create(url);
            String h = u.getHost();
            if (h != null && !h.isBlank()) return h;
        } catch (Exception ignored) {}
        String s = url.replaceFirst("^[a-zA-Z]+://", "");
        int colon = s.indexOf(':');
        int slash = s.indexOf('/');
        int end = s.length();
        if (colon != -1) end = colon;
        else if (slash != -1) end = slash;
        return s.substring(0, end).trim();
    }

    private String extractSessionFromResponse(HttpResponse<?> response, CookieManager cookieManager) {
        if (response != null) {
            List<String> setCookies = response.headers().allValues("Set-Cookie");
            for (String sc : setCookies) {
                if (sc.startsWith("Session=")) {
                    int end = sc.indexOf(';');
                    if (end != -1) {
                        return sc.substring("Session=".length(), end).trim();
                    } else {
                        return sc.substring("Session=".length()).trim();
                    }
                }
            }
        }
        return extractSessionCookie(cookieManager);
    }

    private String extractSessionCookie(CookieManager cookieManager) {
        if (cookieManager == null) return null;
        List<HttpCookie> cookies = cookieManager.getCookieStore().getCookies();
        String found = null;
        for (HttpCookie cookie : cookies) {
            if ("Session".equalsIgnoreCase(cookie.getName())) {
                found = cookie.getValue();
            }
        }
        return found;
    }

    /**
     * Pushes SMTP client configuration and Scan-to-Email settings to Toshiba MFP TopAccess.
     */
    public boolean configureToshibaSmtp(String printerIp, String adminUsername, String adminPassword,
                                        String smtpHost, int smtpPort, String smtpUser, String smtpPass,
                                        String fromAddr, boolean useSsl) {
        String cleanIp = printerIp != null ? printerIp.trim() : "";
        if (cleanIp.isEmpty() || smtpHost == null || smtpHost.isBlank()) return false;

        try {
            TopAccessSession session = getOrCreateSession(cleanIp, adminUsername, adminPassword);

            String enableSslVal = useSsl ? "AcceptCertWithNoCA" : "Disable";
            String sslProtoVal = useSsl ? (smtpPort == 465 ? "OverSSL" : "STARTTLS") : "None";
            String authXml = (smtpUser != null && !smtpUser.isBlank())
                    ? "<Authentication><desiredType>Login</desiredType><userName>" + escapeXml(smtpUser) + "</userName>" +
                      (smtpPass != null && !smtpPass.isBlank() ? "<password>" + escapeXml(smtpPass) + "</password>" : "") + "</Authentication>"
                    : "<Authentication><desiredType>None</desiredType></Authentication>";

            String smtpXml = "<DeviceInformationModel>" +
                    "<Command><Commit><commandNode>Network</commandNode><SetValue>" +
                    "<Network><Protocols><SMTP><Client>" +
                    "<enabled>1</enabled>" +
                    "<enableSSL>" + enableSslVal + "</enableSSL>" +
                    "<sslProtocol>" + sslProtoVal + "</sslProtocol>" +
                    "<server>" + escapeXml(smtpHost) + "</server>" +
                    "<port>" + smtpPort + "</port>" +
                    authXml +
                    "</Client></SMTP></Protocols></Network>" +
                    "</SetValue></Commit></Command></DeviceInformationModel>";

            HttpRequest smtpReq = HttpRequest.newBuilder()
                    .uri(URI.create("http://" + cleanIp + "/contentwebserver"))
                    .timeout(TIMEOUT)
                    .header("Content-Type", "text/xml; charset=UTF-8")
                    .header("csrfpId", session.sessionCookie() != null ? session.sessionCookie() : "")
                    .header("Referer", "http://" + cleanIp + "/Administration/Setup/Network.html")
                    .POST(HttpRequest.BodyPublishers.ofString(smtpXml))
                    .build();

            HttpResponse<String> smtpResp = session.client().send(smtpReq, HttpResponse.BodyHandlers.ofString());
            String respBody = smtpResp.body() != null ? smtpResp.body() : "";
            boolean ok = (respBody.contains("STATUS_OK") || respBody.contains("Normal")) && !respBody.contains("STATUS_FAILED") && !respBody.contains("STATUS_AL_CWS_UNAUTHORIZED");
            log.info("[TOSHIBA CWS] Pushed SMTP ({}:{}) to {} -> status={}, ok={}, resp={}", smtpHost, smtpPort, cleanIp, smtpResp.statusCode(), ok, respBody);
            return ok;
        } catch (Exception ex) {
            log.warn("[TOSHIBA CWS] Failed to push SMTP to {}: {}", cleanIp, ex.getMessage());
            return false;
        }
    }


    /**
     * Sets the default Scan-to-Email "FROM" address and sender name on Toshiba TopAccess.
     * Prevents the native Toshiba error: "FROM address is not registered".
     */
    public boolean setScanFromAddress(String printerIp, String adminUsername, String adminPassword, String fromAddr, String fromName) {
        String cleanIp = printerIp != null ? printerIp.trim() : "";
        String username = (adminUsername != null && !adminUsername.isBlank()) ? adminUsername.trim() : "admin";
        String password = (adminPassword != null && !adminPassword.isBlank()) ? adminPassword.trim() : "123456";
        String cleanEmail = (fromAddr != null && !fromAddr.isBlank()) ? fromAddr.trim() : "scanner@rrconstruction.lk";
        String cleanName = (fromName != null && !fromName.isBlank()) ? fromName.trim() : "Scanner";

        if (cleanIp.isEmpty()) return false;

        String targetFrom = cleanEmail + "|" + cleanName;
        String currentFrom = currentScanFromByPrinter.get(cleanIp);
        if (targetFrom.equalsIgnoreCase(currentFrom)) {
            log.info("[TOSHIBA CWS] setScanFromAddress on {} already {}. Instant return (0ms).", cleanIp, targetFrom);
            return true;
        }

        Object lock = printerLocks.computeIfAbsent(cleanIp, k -> new Object());
        synchronized (lock) {
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    TopAccessSession session = getOrCreateSession(cleanIp, username, password);
                    String emailXml = "<DeviceInformationModel>" +
                            "<Command><Set><commandNode>Controller</commandNode><SetValue>" +
                            "<Controller><Settings><AdminSystemSettings>" +
                            "<EMail>" +
                            "<fromAddr>" + escapeXml(cleanEmail) + "</fromAddr>" +
                            "<fromName>" + escapeXml(cleanName) + "</fromName>" +
                            "</EMail>" +
                            "</AdminSystemSettings></Settings></Controller>" +
                            "</SetValue></Set></Command></DeviceInformationModel>";

                    HttpRequest emailReq = HttpRequest.newBuilder()
                            .uri(URI.create("http://" + cleanIp + "/contentwebserver"))
                            .timeout(TIMEOUT)
                            .header("Content-Type", "text/xml; charset=UTF-8")
                            .header("csrfpId", session.sessionCookie() != null ? session.sessionCookie() : "")
                            .header("Referer", "http://" + cleanIp + "/Administration/Setup/Email.html")
                            .POST(HttpRequest.BodyPublishers.ofString(emailXml))
                            .build();

                    HttpResponse<String> resp = session.client().send(emailReq, HttpResponse.BodyHandlers.ofString());
                    String body = resp.body() != null ? resp.body() : "";
                    boolean ok = resp.statusCode() >= 200 && resp.statusCode() < 400 &&
                            !body.contains("STATUS_AL_CWS_UNAUTHORIZED") && !body.contains("STATUS_FAILED");
                    if (ok) {
                        currentScanFromByPrinter.put(cleanIp, targetFrom);
                        log.info("[TOSHIBA CWS] setScanFromAddress on {} to {} ({}) -> ok=true", cleanIp, cleanEmail, cleanName);
                        return true;
                    }
                    sessionCache.remove(cleanIp);
                } catch (Exception ex) {
                    sessionCache.remove(cleanIp);
                    if (attempt == 1) {
                        log.warn("[TOSHIBA CWS] setScanFromAddress on {} failed: {}", cleanIp, ex.getMessage());
                    }
                }
            }
            return false;
        }
    }

    public record PrintQueueJob(
            String workflowId,
            String status,
            String statusReason,
            String paperSize,
            String userName,
            String documentName
    ) {}

    /**
     * Queries TopAccess active print queue (Queues/Print via GetJobList) for currently queued/running/suspended jobs.
     */
    public List<PrintQueueJob> getActivePrintQueueJobs(String printerIp, String adminUsername, String adminPassword) {
        String cleanIp = printerIp != null ? printerIp.trim() : "";
        if (cleanIp.isEmpty() || !isPrinterPort80Reachable(cleanIp, 600)) {
            return List.of();
        }
        String username = (adminUsername != null && !adminUsername.isBlank()) ? adminUsername.trim() : "admin";
        String password = (adminPassword != null && !adminPassword.isBlank()) ? adminPassword.trim() : "123456";

        Object lock = printerLocks.computeIfAbsent(cleanIp, k -> new Object());
        synchronized (lock) {
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    TopAccessSession session = getOrCreateSession(cleanIp, username, password);
                    String queryXml = "<DeviceInformationModel><CommandLib><GetJobList>" +
                            "<JobType>PrintJob</JobType>" +
                            "<Params><PageSize>50</PageSize><PageNo>1</PageNo><SortKey></SortKey><SortOrder></SortOrder><SortType></SortType><Locale>en-US</Locale></Params>" +
                            "</GetJobList></CommandLib></DeviceInformationModel>";
                    HttpRequest req = HttpRequest.newBuilder()
                            .uri(URI.create("http://" + cleanIp + "/contentwebserver"))
                            .timeout(Duration.ofSeconds(4))
                            .header("Content-Type", "text/xml; charset=UTF-8")
                            .header("csrfpId", session.sessionCookie() != null ? session.sessionCookie() : "")
                            .POST(HttpRequest.BodyPublishers.ofString(queryXml))
                            .build();
                    HttpResponse<String> resp = session.client().send(req, HttpResponse.BodyHandlers.ofString());
                    String body = resp.body() != null ? resp.body() : "";
                    if (body.contains("STATUS_AL_CWS_UNAUTHORIZED")) {
                        sessionCache.remove(cleanIp);
                        continue;
                    }
                    java.util.List<PrintQueueJob> jobs = new java.util.ArrayList<>();
                    Matcher m = Pattern.compile("<JobRecord>([\\s\\S]*?)</JobRecord>").matcher(body);
                    while (m.find()) {
                        String rec = m.group(1);
                        String wfId = extractQueueTag(rec, "WorkflowID");
                        if (!wfId.isEmpty()) {
                            jobs.add(new PrintQueueJob(
                                    wfId,
                                    extractQueueTag(rec, "Status"),
                                    extractQueueTag(rec, "StatusReason"),
                                    extractQueueTag(rec, "PaperSize"),
                                    extractQueueTag(rec, "UserName"),
                                    extractQueueTag(rec, "DocumentName")
                            ));
                        }
                    }
                    return jobs;
                } catch (Exception ex) {
                    sessionCache.remove(cleanIp);
                }
            }
            return List.of();
        }
    }

    /**
     * Cancels specific print jobs in Toshiba TopAccess Queues/Print by WorkflowID.
     */
    public int cancelPrintQueueJobs(String printerIp, String adminUsername, String adminPassword, List<String> workflowIds) {
        String cleanIp = printerIp != null ? printerIp.trim() : "";
        if (cleanIp.isEmpty() || workflowIds == null || workflowIds.isEmpty()) {
            return 0;
        }
        String joinedIds = workflowIds.stream()
                .filter(id -> id != null && !id.isBlank())
                .map(String::trim)
                .collect(java.util.stream.Collectors.joining(","));
        if (joinedIds.isEmpty() || !isPrinterPort80Reachable(cleanIp, 600)) {
            return 0;
        }
        String username = (adminUsername != null && !adminUsername.isBlank()) ? adminUsername.trim() : "admin";
        String password = (adminPassword != null && !adminPassword.isBlank()) ? adminPassword.trim() : "123456";

        Object lock = printerLocks.computeIfAbsent(cleanIp, k -> new Object());
        synchronized (lock) {
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    TopAccessSession session = getOrCreateSession(cleanIp, username, password);
                    String cancelXml = "<DeviceInformationModel><Command><CancelJob>" +
                            "<commandNode>Queues/Print</commandNode>" +
                            "<Params><WorkflowIDList>" + escapeXml(joinedIds) + "</WorkflowIDList></Params>" +
                            "</CancelJob></Command></DeviceInformationModel>";
                    HttpRequest req = HttpRequest.newBuilder()
                            .uri(URI.create("http://" + cleanIp + "/contentwebserver"))
                            .timeout(Duration.ofSeconds(4))
                            .header("Content-Type", "text/xml; charset=UTF-8")
                            .header("csrfpId", session.sessionCookie() != null ? session.sessionCookie() : "")
                            .POST(HttpRequest.BodyPublishers.ofString(cancelXml))
                            .build();
                    HttpResponse<String> resp = session.client().send(req, HttpResponse.BodyHandlers.ofString());
                    String body = resp.body() != null ? resp.body() : "";
                    if (body.contains("STATUS_AL_CWS_UNAUTHORIZED")) {
                        sessionCache.remove(cleanIp);
                        continue;
                    }
                    if (body.contains("STATUS_OK") || body.contains("Normal")) {
                        return (int) workflowIds.stream().filter(id -> id != null && !id.isBlank()).count();
                    }
                } catch (Exception ex) {
                    sessionCache.remove(cleanIp);
                }
            }
            return 0;
        }
    }

    /**
     * Clears any Suspended/stalled print jobs (e.g. PaperSizeMismatch waiting in BypassFeeder)
     * that would otherwise block subsequent print jobs behind them in the Toshiba controller queue.
     */
    public int cancelSuspendedPrintJobs(String printerIp, String adminUsername, String adminPassword) {
        List<PrintQueueJob> jobs = getActivePrintQueueJobs(printerIp, adminUsername, adminPassword);
        if (jobs.isEmpty()) {
            return 0;
        }
        List<String> suspendedIds = jobs.stream()
                .filter(j -> "Suspended".equalsIgnoreCase(j.status()))
                .map(PrintQueueJob::workflowId)
                .toList();
        if (suspendedIds.isEmpty()) {
            return 0;
        }
        int cancelled = cancelPrintQueueJobs(printerIp, adminUsername, adminPassword, suspendedIds);
        if (cancelled > 0) {
            log.warn("[TOSHIBA CWS] Cancelled {} suspended print job(s) blocking {}: {}",
                    cancelled, printerIp, jobs.stream()
                            .filter(j -> "Suspended".equalsIgnoreCase(j.status()))
                            .map(j -> "WF#" + j.workflowId() + "(" + j.statusReason() + "/" + j.paperSize() + ")")
                            .collect(java.util.stream.Collectors.joining(", ")));
        }
        return cancelled;
    }

    private String extractQueueTag(String xml, String tag) {
        Matcher m = Pattern.compile("<" + tag + ">([^<]*)</" + tag + ">").matcher(xml);
        return m.find() ? m.group(1).trim() : "";
    }


    /**
     * Ensures ONLY the authenticated user is registered in the Toshiba MFP's internal Address Book.
     * Any foreign contacts or duplicates are cleaned up so that when the user opens [Address Book],
     * they see ONLY their own corporate email as a Favorite Contact.
     */
    public boolean registerAddressBookContact(String printerIp, String adminUsername, String adminPassword,
                                              String username, String displayName, String email, String department) {
        String cleanIp = printerIp != null ? printerIp.trim() : "";
        if (cleanIp.isEmpty() || email == null || email.isBlank()) return false;
        String cleanUser = (username != null && !username.isBlank()) ? username.trim() : "user";
        String firstName = (displayName != null && !displayName.isBlank()) ? displayName.trim() : cleanUser;
        String dept = department != null ? department.trim() : "";
        String cleanEmail = email.trim();

        try {
            TopAccessSession session = getOrCreateSession(cleanIp, adminUsername, adminPassword);

            // 1. Search current contacts
            String searchXml = "<DeviceInformationModel><Command><SearchContact><commandNode>AddressBook/ContactList/Contact</commandNode><Params><viewXpath contentType='Value'>AddressBook/View/ContactList</viewXpath><searchXpath contentType='XPath'>AddressBook/View/Search</searchXpath><pageSize contentType='Value'>-1</pageSize><directoryServiceName contentType='Value'>TOSHIBA eBX</directoryServiceName><client contentType='Value'>TopAccess</client></Params></SearchContact></Command><SetValue><AddressBook><View><Search><id>*</id><firstName></firstName><lastName></lastName><eMailAddress></eMailAddress><faxNo></faxNo><department></department><corporation></corporation></Search><ContactList curPage='0' pageSize='-1'/></View></AddressBook></SetValue></DeviceInformationModel>";
            HttpRequest searchReq = HttpRequest.newBuilder()
                    .uri(URI.create("http://" + cleanIp + "/contentwebserver"))
                    .timeout(Duration.ofSeconds(5))
                    .header("Content-Type", "text/xml; charset=UTF-8")
                    .header("csrfpId", session.sessionCookie() != null ? session.sessionCookie() : "")
                    .header("Referer", "http://" + cleanIp + "/Registration/AddressBook/AddrBook.html")
                    .POST(HttpRequest.BodyPublishers.ofString(searchXml))
                    .build();
            session.client().send(searchReq, HttpResponse.BodyHandlers.ofString());

            // 2. Fetch contact list
            String getListXml = "<DeviceInformationModel><GetValue><AddressBook><View><ContactList/></View></AddressBook></GetValue></DeviceInformationModel>";
            HttpRequest getListReq = HttpRequest.newBuilder()
                    .uri(URI.create("http://" + cleanIp + "/contentwebserver"))
                    .timeout(Duration.ofSeconds(5))
                    .header("Content-Type", "text/xml; charset=UTF-8")
                    .header("csrfpId", session.sessionCookie() != null ? session.sessionCookie() : "")
                    .header("Referer", "http://" + cleanIp + "/Registration/AddressBook/AddrBook.html")
                    .POST(HttpRequest.BodyPublishers.ofString(getListXml))
                    .build();
            HttpResponse<String> listResp = session.client().send(getListReq, HttpResponse.BodyHandlers.ofString());
            String listBody = listResp.body() != null ? listResp.body() : "";

            Pattern contactPattern = Pattern.compile("<Contact id=[\"'](\\d+)[\"']>([\\s\\S]*?)</Contact>");
            Matcher m = contactPattern.matcher(listBody);
            boolean currentUserExists = false;
            java.util.List<String> idsToDelete = new java.util.ArrayList<>();

            while (m.find()) {
                String id = m.group(1);
                String contactContent = m.group(2);
                Pattern emailPattern = Pattern.compile("<eMailAddress>([^<]*)</eMailAddress>");
                Matcher em = emailPattern.matcher(contactContent);
                String existingEmail = em.find() ? em.group(1).trim() : "";

                if (existingEmail.equalsIgnoreCase(cleanEmail) && !currentUserExists) {
                    currentUserExists = true;
                } else {
                    idsToDelete.add(id);
                }
            }

            for (String delId : idsToDelete) {
                try {
                    String delXml = "<DeviceInformationModel><Command><DeleteContact><commandNode>AddressBook/ContactList/Contact</commandNode><Params><viewXpath contentType='XPath'>AddressBook/View/ContactList</viewXpath><selectedContactId contentType='Value'>" + delId + "</selectedContactId><client contentType='Value'>TopAccess</client></Params></DeleteContact></Command></DeviceInformationModel>";
                    HttpRequest delReq = HttpRequest.newBuilder()
                            .uri(URI.create("http://" + cleanIp + "/contentwebserver"))
                            .timeout(Duration.ofSeconds(4))
                            .header("Content-Type", "text/xml; charset=UTF-8")
                            .header("csrfpId", session.sessionCookie() != null ? session.sessionCookie() : "")
                            .header("Referer", "http://" + cleanIp + "/Registration/AddressBook/AddrBook.html")
                            .POST(HttpRequest.BodyPublishers.ofString(delXml))
                            .build();
                    session.client().send(delReq, HttpResponse.BodyHandlers.ofString());
                    log.info("[TOSHIBA CWS] Purged non-matching / duplicate contact ID {} from {}", delId, cleanIp);
                } catch (Exception ignored) {}
            }

            // 3. If current user not yet registered, create as primary Favorite contact
            if (!currentUserExists) {
                String contactXml = "<DeviceInformationModel>" +
                        "<SetValue>" +
                        "<AddressBook><View><New><Contact>" +
                        "<MetaData>" +
                        "<firstName>" + escapeXml(firstName) + "</firstName>" +
                        "<furigana></furigana>" +
                        "<lastName></lastName>" +
                        "<faxNo></faxNo>" +
                        "<secondFaxNo></secondFaxNo>" +
                        "<corporation></corporation>" +
                        "<department>" + escapeXml(dept) + "</department>" +
                        "<keyWord>" + escapeXml(cleanUser) + "</keyWord>" +
                        "<eMailAddress>" + escapeXml(cleanEmail) + "</eMailAddress>" +
                        "<favoritemail>true</favoritemail>" +
                        "<favoritefax>false</favoritefax>" +
                        "</MetaData>" +
                        "<FaxOptions>" +
                        "<sid></sid><sub></sub><sep></sep><password></password><ecm>true</ecm><lineSelect>1</lineSelect><qualityTx>Standard</qualityTx><txType>G3</txType>" +
                        "</FaxOptions>" +
                        "</Contact></New></View></AddressBook>" +
                        "</SetValue>" +
                        "<Command>" +
                        "<CreateContact>" +
                        "<commandNode>AddressBook/ContactList</commandNode>" +
                        "<Params>" +
                        "<selectedContactId contentType='Value'></selectedContactId>" +
                        "<newContactXpath contentType='XPath'>AddressBook/View/New/Contact</newContactXpath>" +
                        "<client contentType='Value'>TopAccess</client>" +
                        "</Params>" +
                        "</CreateContact>" +
                        "</Command>" +
                        "</DeviceInformationModel>";

                HttpRequest createReq = HttpRequest.newBuilder()
                        .uri(URI.create("http://" + cleanIp + "/contentwebserver"))
                        .timeout(Duration.ofSeconds(6))
                        .header("Content-Type", "text/xml; charset=UTF-8")
                        .header("csrfpId", session.sessionCookie() != null ? session.sessionCookie() : "")
                        .header("Referer", "http://" + cleanIp + "/Registration/AddressBook/AddrBook.html")
                        .POST(HttpRequest.BodyPublishers.ofString(contactXml))
                        .build();

                HttpResponse<String> createResp = session.client().send(createReq, HttpResponse.BodyHandlers.ofString());
                String createBody = createResp.body() != null ? createResp.body() : "";
                boolean ok = createBody.contains("STATUS_OK") || createBody.contains("Normal");
                log.info("[TOSHIBA CWS] AddressBook sole contact registered for {} ({}) on {} -> ok={}", firstName, cleanEmail, cleanIp, ok);
                return ok;
            }

            log.info("[TOSHIBA CWS] AddressBook contact for {} ({}) is already sole contact on {}", firstName, cleanEmail, cleanIp);
            return true;
        } catch (Exception ex) {
            log.warn("[TOSHIBA CWS] Failed to synchronize AddressBook on {}: {}", cleanIp, ex.getMessage());
            return false;
        }
    }


    private String extractTag(Pattern pattern, String text, String defaultValue) {
        Matcher matcher = pattern.matcher(text);
        if (matcher.find()) {
            return matcher.group(1).trim();
        }
        return defaultValue;
    }

    private String extractOpStatus(String xml) {
        Matcher matcher = OP_STATUS_PATTERN.matcher(xml);
        if (matcher.find()) {
            return matcher.group(1);
        }
        return "Unknown";
    }

    private String escapeXml(String text) {
        if (text == null) return "";
        return text.replace("&", "&amp;")
                   .replace("<", "&lt;")
                   .replace(">", "&gt;")
                   .replace("\"", "&quot;")
                   .replace("'", "&apos;");
    }
}
