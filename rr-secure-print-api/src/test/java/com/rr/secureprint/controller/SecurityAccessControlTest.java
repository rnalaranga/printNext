package com.rr.secureprint.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rr.secureprint.dto.LoginRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "app.printer.simulation-mode=true")
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class SecurityAccessControlTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void unauthenticatedRequestsToProtectedEndpointsShouldReturn401() throws Exception {
        mockMvc.perform(get("/api/admin/printers"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("Authentication required"));

        mockMvc.perform(get("/api/admin/technicians"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/admin/reports/summary"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/admin/maintenance"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/jobs"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/station/reset-kiosk"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void regularUserShouldReceive403OnAdminEndpointsEvenFromLocalhost() throws Exception {
        MockHttpSession userSession = new MockHttpSession();
        LoginRequest loginRequest = new LoginRequest("rr", "1234", "1234", null);

        mockMvc.perform(post("/api/auth/login")
                        .session(userSession)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(loginRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true));

        mockMvc.perform(get("/api/jobs").session(userSession))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/admin/printers").session(userSession))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("Admin privileges required"));

        mockMvc.perform(get("/api/admin/virtual-queue/all").session(userSession))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/admin/technicians").session(userSession))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/admin/reports/summary").session(userSession))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/station/reset-kiosk").session(userSession))
                .andExpect(status().isForbidden());
    }

    @Test
    void adminUserShouldAccessAdminEndpoints() throws Exception {
        MockHttpSession adminSession = new MockHttpSession();
        LoginRequest loginRequest = new LoginRequest("admin", "9999", "9999", null);

        mockMvc.perform(post("/api/auth/login")
                        .session(adminSession)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(loginRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true))
                .andExpect(jsonPath("$.role").value("ADMIN"));

        mockMvc.perform(get("/api/admin/printers").session(adminSession))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/admin/virtual-queue").session(adminSession))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/admin/technicians").session(adminSession))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/admin/reports/summary").session(adminSession))
                .andExpect(status().isOk());
    }

    @Test
    void spoolAgentShouldAuthenticateWithHeaderKeyOrLoopback() throws Exception {
        // Remote host without key is blocked
        mockMvc.perform(get("/api/admin/virtual-queue")
                        .with(req -> {
                            req.setRemoteAddr("192.168.1.55");
                            return req;
                        }))
                .andExpect(status().isUnauthorized());

        // Remote host with valid X-Spool-Agent-Key is allowed
        mockMvc.perform(get("/api/admin/virtual-queue")
                        .header("X-Spool-Agent-Key", "nexPrint-Spool-Agent-2026")
                        .with(req -> {
                            req.setRemoteAddr("192.168.1.55");
                            return req;
                        }))
                .andExpect(status().isOk());
    }

    @Test
    void technicianKioskAuthEndpointShouldRemainPublic() throws Exception {
        mockMvc.perform(post("/api/admin/technicians/auth")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pin\":\"0000\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.authenticated").value(false));
    }

    @Test
    void unauthenticatedNonPrinterRemoteShouldBeBlockedFromStationControlAndSimulation() throws Exception {
        mockMvc.perform(post("/api/station/auto-lock")
                        .with(req -> {
                            req.setRemoteAddr("192.168.1.99");
                            return req;
                        }))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/station/restore-screen")
                        .with(req -> {
                            req.setRemoteAddr("192.168.1.99");
                            return req;
                        }))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/simulation/print"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void encryptedLoginPayloadShouldAuthenticateAndTamperedPayloadShouldFail() throws Exception {
        var keyRes = mockMvc.perform(get("/api/auth/public-key"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.algorithm").value("RSA-OAEP-256"))
                .andExpect(jsonPath("$.publicKey").isNotEmpty())
                .andReturn();

        var keyJson = objectMapper.readTree(keyRes.getResponse().getContentAsString());
        byte[] pubBytes = java.util.Base64.getDecoder().decode(keyJson.get("publicKey").asText());
        java.security.PublicKey pubKey = java.security.KeyFactory.getInstance("RSA")
                .generatePublic(new java.security.spec.X509EncodedKeySpec(pubBytes));

        javax.crypto.Cipher cipher = javax.crypto.Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, pubKey,
                new javax.crypto.spec.OAEPParameterSpec("SHA-256", "MGF1",
                        java.security.spec.MGF1ParameterSpec.SHA256, javax.crypto.spec.PSource.PSpecified.DEFAULT));
        String plainJson = objectMapper.writeValueAsString(new LoginRequest("admin", "9999", "9999", null));
        String encryptedB64 = java.util.Base64.getEncoder().encodeToString(
                cipher.doFinal(plainJson.getBytes(java.nio.charset.StandardCharsets.UTF_8)));

        String body = objectMapper.writeValueAsString(java.util.Map.of("encryptedPayload", encryptedB64));
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true))
                .andExpect(jsonPath("$.role").value("ADMIN"));

        // Invalid ciphertext must return 401
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"encryptedPayload\":\"invalid-ciphertext\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.authenticated").value(false));
    }
}
