package com.rr.secureprint.controller;

import com.rr.secureprint.dto.AuthResponse;
import com.rr.secureprint.dto.LoginRequest;
import com.rr.secureprint.entity.UserEntity;
import com.rr.secureprint.service.AuthService;
import com.rr.secureprint.service.LoginCryptoService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.Optional;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;
    private final LoginCryptoService loginCryptoService;

    public AuthController(AuthService authService, LoginCryptoService loginCryptoService) {
        this.authService = authService;
        this.loginCryptoService = loginCryptoService;
    }

    @GetMapping("/public-key")
    public ResponseEntity<Map<String, String>> getPublicKey() {
        return ResponseEntity.ok(loginCryptoService.getPublicKeyInfo());
    }

    @PostMapping("/login")
    public ResponseEntity<AuthResponse> login(@RequestBody LoginRequest request, HttpServletRequest httpRequest) {
        LoginRequest effectiveRequest = request;
        if (request != null && request.encryptedPayload() != null && !request.encryptedPayload().isBlank()) {
            try {
                LoginRequest decrypted = loginCryptoService.decryptLoginPayload(request.encryptedPayload());
                String pIp = decrypted.printerIp() != null ? decrypted.printerIp() : request.printerIp();
                String pCode = decrypted.printerCode() != null ? decrypted.printerCode() : request.printerCode();
                effectiveRequest = new LoginRequest(
                        decrypted.username(),
                        decrypted.password(),
                        decrypted.pin(),
                        decrypted.badgeId(),
                        pIp,
                        pCode,
                        null
                );
            } catch (IllegalArgumentException ex) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                        .body(AuthResponse.failure("Encrypted login payload could not be verified. Please refresh and try again."));
            }
        }

        AuthResponse response = authService.login(effectiveRequest, httpRequest);
        if (response.authenticated()) {
            return ResponseEntity.ok(response);
        } else if (response.unregisteredCard()) {
            // Return 200 OK so client receives card info cleanly for Self-Association without a generic 401 error
            return ResponseEntity.ok(response);
        } else {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(response);
        }
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(@RequestBody(required = false) java.util.Map<String, String> body, HttpServletRequest httpRequest) {
        String printerIp = (body != null) ? body.get("printerIp") : null;
        String printerCode = (body != null) ? body.get("printerCode") : null;
        authService.logout(httpRequest, printerIp, printerCode);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/current")
    public ResponseEntity<AuthResponse> getCurrentUser(HttpServletRequest httpRequest) {
        Optional<UserEntity> userOpt = authService.getCurrentUser(httpRequest);
        if (userOpt.isPresent()) {
            UserEntity user = userOpt.get();
            return ResponseEntity.ok(AuthResponse.success(
                    user.getUsername(),
                    user.getDisplayName(),
                    user.getUserSid(),
                    user.getDepartment(),
                    user.getRole(),
                    user.getPrintCount(),
                    user.getCopyCount(),
                    user.getScanCount(),
                    user.getEmail()
            ));
        }
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
    }
}
