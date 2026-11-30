package com.rr.secureprint.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * Lightweight RFB (VNC) client for Toshiba e-BRIDGE Next (28-Series) MFPs.
 * Triggers an instant (~350ms) physical [HOME] -> [Copy / Scan / Print] panel transition
 * via Toshiba's built-in VNC server (Port 5900), bypassing the 15-second EWB AutoClear delay.
 */
@Service
public class ToshibaVncService {

    private static final Logger log = LoggerFactory.getLogger(ToshibaVncService.class);
    private static final int VNC_PORT = 5900;
    private static final String DEFAULT_VNC_PASSWORD = "d9kvgn";

    // Virtual hard-key & Public Home coordinates on 1280x600 Toshiba VNC framebuffer
    private static final int HOME_BTN_X = 1152;
    private static final int HOME_BTN_Y = 115;
    private static final int RESET_BTN_X = 1152;
    private static final int RESET_BTN_Y = 370;

    private static final int ICON_COPY_X = 130;
    private static final int ICON_COPY_Y = 345;
    private static final int ICON_SCAN_X = 275;
    private static final int ICON_SCAN_Y = 345;
    private static final int ICON_PRINT_X = 535;
    private static final int ICON_PRINT_Y = 180;

    public boolean isVncPortOpen(String printerIp, int timeoutMs) {
        if (printerIp == null || printerIp.isBlank()) return false;
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(printerIp.trim(), VNC_PORT), timeoutMs);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    /**
     * Connects to the MFP's VNC server, clicks the virtual [HOME] hard key,
     * waits briefly for Public Home to render, and clicks the requested native app icon.
     */
    public boolean openNativeScreenViaVnc(String printerIp, String targetScreen) {
        return openNativeScreenViaVnc(printerIp, DEFAULT_VNC_PASSWORD, targetScreen);
    }

    public boolean openNativeScreenViaVnc(String printerIp, String vncPassword, String targetScreen) {
        String cleanIp = printerIp != null ? printerIp.trim() : "";
        String pass = (vncPassword != null && !vncPassword.isBlank()) ? vncPassword : DEFAULT_VNC_PASSWORD;
        String screen = targetScreen != null ? targetScreen.trim() : "Copy";
        if (cleanIp.isEmpty()) return false;

        long t0 = System.currentTimeMillis();
        try (Socket sock = new Socket()) {
            sock.connect(new InetSocketAddress(cleanIp, VNC_PORT), 1500);
            sock.setSoTimeout(2500);
            DataInputStream in = new DataInputStream(new BufferedInputStream(sock.getInputStream()));
            DataOutputStream out = new DataOutputStream(sock.getOutputStream());

            if (!authenticateRfb(in, out, pass)) {
                return false;
            }

            // 1. Click physical [HOME] key on the right-hand virtual keypad
            sendClick(out, HOME_BTN_X, HOME_BTN_Y);

            if (!"Home".equalsIgnoreCase(screen)) {
                Thread.sleep(280);
                int targetX = ICON_COPY_X;
                int targetY = ICON_COPY_Y;
                if ("Scan".equalsIgnoreCase(screen)) {
                    targetX = ICON_SCAN_X;
                    targetY = ICON_SCAN_Y;
                } else if ("Print".equalsIgnoreCase(screen) || "USB".equalsIgnoreCase(screen)) {
                    targetX = ICON_PRINT_X;
                    targetY = ICON_PRINT_Y;
                }
                sendClick(out, targetX, targetY);
            }

            log.info("[TOSHIBA VNC] Instant native screen jump to '{}' on {} completed in {}ms",
                    screen, cleanIp, (System.currentTimeMillis() - t0));
            return true;
        } catch (Exception ex) {
            log.warn("[TOSHIBA VNC] Instant screen jump to '{}' on {} failed: {}", screen, cleanIp, ex.getMessage());
            return false;
        }
    }

    /**
     * Presses the yellow [RESET //] key via VNC so the MFP immediately drops back to DefaultScreen (EWB).
     */
    public boolean sendResetKeyViaVnc(String printerIp) {
        String cleanIp = printerIp != null ? printerIp.trim() : "";
        if (cleanIp.isEmpty()) return false;
        try (Socket sock = new Socket()) {
            sock.connect(new InetSocketAddress(cleanIp, VNC_PORT), 1200);
            sock.setSoTimeout(2000);
            DataInputStream in = new DataInputStream(new BufferedInputStream(sock.getInputStream()));
            DataOutputStream out = new DataOutputStream(sock.getOutputStream());
            if (!authenticateRfb(in, out, DEFAULT_VNC_PASSWORD)) {
                return false;
            }
            sendClick(out, RESET_BTN_X, RESET_BTN_Y);
            log.info("[TOSHIBA VNC] Sent [RESET //] key on {}", cleanIp);
            return true;
        } catch (Exception ex) {
            log.debug("[TOSHIBA VNC] sendResetKeyViaVnc on {} failed: {}", cleanIp, ex.getMessage());
            return false;
        }
    }

    private boolean authenticateRfb(DataInputStream in, DataOutputStream out, String pass) throws Exception {
        byte[] banner = new byte[12];
        in.readFully(banner);
        out.write("RFB 003.008\n".getBytes(StandardCharsets.US_ASCII));
        out.flush();

        int numSecTypes = in.readUnsignedByte();
        if (numSecTypes == 0) return false;
        byte[] secTypes = new byte[numSecTypes];
        in.readFully(secTypes);

        boolean hasVncAuth = false;
        boolean hasNone = false;
        for (byte b : secTypes) {
            int t = b & 0xFF;
            if (t == 2) hasVncAuth = true;
            if (t == 1) hasNone = true;
        }

        if (hasVncAuth) {
            out.writeByte(2);
            out.flush();
            byte[] challenge = new byte[16];
            in.readFully(challenge);
            byte[] key = new byte[8];
            byte[] pBytes = pass.getBytes(StandardCharsets.US_ASCII);
            for (int i = 0; i < Math.min(8, pBytes.length); i++) {
                key[i] = (byte) (Integer.reverse(pBytes[i] & 0xFF) >>> 24);
            }
            Cipher cipher = Cipher.getInstance("DES/ECB/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "DES"));
            out.write(cipher.doFinal(challenge));
            out.flush();
            int authResult = in.readInt();
            if (authResult != 0) {
                log.warn("[TOSHIBA VNC] VNC authentication failed (code={})", authResult);
                return false;
            }
        } else if (hasNone) {
            out.writeByte(1);
            out.flush();
        } else {
            return false;
        }

        out.writeByte(1); // shared-flag = 1
        out.flush();

        // Read ServerInit header (width, height, 16-byte PixelFormat, nameLen, name)
        in.readUnsignedShort();
        in.readUnsignedShort();
        in.readFully(new byte[16]);
        int nameLen = in.readInt();
        if (nameLen > 0 && nameLen < 4096) {
            in.readFully(new byte[nameLen]);
        }
        return true;
    }

    private void sendClick(DataOutputStream out, int x, int y) throws Exception {
        // Button down
        out.writeByte(5);
        out.writeByte(1);
        out.writeShort(x);
        out.writeShort(y);
        out.flush();

        Thread.sleep(50);

        // Button up
        out.writeByte(5);
        out.writeByte(0);
        out.writeShort(x);
        out.writeShort(y);
        out.flush();
    }
}
