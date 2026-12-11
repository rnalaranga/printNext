package com.rr.secureprint.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rr.secureprint.dto.LoginRequest;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import javax.crypto.Cipher;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.MGF1ParameterSpec;
import java.util.Base64;
import java.util.Map;

/**
 * Provides ephemeral RSA-2048 OAEP (SHA-256 + MGF1-SHA-256) transport encryption
 * for login credentials so passwords, PINs, and badge IDs are never sent in plaintext
 * even when Toshiba EWB terminals connect over plain HTTP.
 */
@Service
public class LoginCryptoService {

    private static final Logger log = LoggerFactory.getLogger(LoginCryptoService.class);
    private static final OAEPParameterSpec OAEP_SHA256_SPEC = new OAEPParameterSpec(
            "SHA-256",
            "MGF1",
            MGF1ParameterSpec.SHA256,
            PSource.PSpecified.DEFAULT
    );

    private final ObjectMapper objectMapper;
    private KeyPair keyPair;
    private String publicKeyBase64;
    private String modulusHex;
    private String exponentHex;

    public LoginCryptoService(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @PostConstruct
    public void init() {
        try {
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
            kpg.initialize(2048);
            this.keyPair = kpg.generateKeyPair();
            RSAPublicKey pub = (RSAPublicKey) keyPair.getPublic();
            this.publicKeyBase64 = Base64.getEncoder().encodeToString(pub.getEncoded());
            this.modulusHex = pub.getModulus().toString(16);
            this.exponentHex = pub.getPublicExponent().toString(16);
            log.info("[LOGIN CRYPTO] Initialized RSA-2048 OAEP-SHA256 transport keypair");
        } catch (Exception e) {
            throw new IllegalStateException("Failed to initialize RSA login keypair", e);
        }
    }

    public Map<String, String> getPublicKeyInfo() {
        return Map.of(
                "algorithm", "RSA-OAEP-256",
                "publicKey", publicKeyBase64,
                "n", modulusHex,
                "e", exponentHex
        );
    }

    public LoginRequest decryptLoginPayload(String encryptedPayloadBase64) {
        try {
            byte[] cipherBytes = Base64.getDecoder().decode(encryptedPayloadBase64.trim());
            Cipher cipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
            cipher.init(Cipher.DECRYPT_MODE, keyPair.getPrivate(), OAEP_SHA256_SPEC);
            byte[] plainBytes = cipher.doFinal(cipherBytes);
            String json = new String(plainBytes, StandardCharsets.UTF_8);
            return objectMapper.readValue(json, LoginRequest.class);
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid or expired encrypted login payload", e);
        }
    }
}
