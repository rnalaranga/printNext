package com.rr.secureprint.config;

import org.apache.catalina.connector.Connector;
import org.apache.coyote.http11.Http11NioProtocol;
import org.apache.tomcat.util.net.SSLHostConfig;
import org.apache.tomcat.util.net.SSLHostConfigCertificate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Adds an HTTPS/TLS Tomcat connector (default port 8443) alongside the HTTP connector (port 8080)
 * so Admin/desktop browsers can use full TLS while Toshiba EWB terminals remain compatible on HTTP.
 */
@Configuration
@ConditionalOnProperty(name = "app.tls.enabled", havingValue = "true", matchIfMissing = true)
public class TlsConnectorConfig {

    private static final Logger log = LoggerFactory.getLogger(TlsConnectorConfig.class);

    @Value("${app.tls.https-port:8443}")
    private int httpsPort;

    @Value("${app.tls.keystore:classpath:nexprint-tls.p12}")
    private String keystoreLocation;

    @Value("${app.tls.keystore-password:nexPrint-TLS-2026}")
    private String keystorePassword;

    @Value("${app.tls.key-alias:nexprint}")
    private String keyAlias;

    @Bean
    public WebServerFactoryCustomizer<TomcatServletWebServerFactory> httpsConnectorCustomizer(ResourceLoader resourceLoader) {
        return factory -> {
            try {
                String resolvedPath = resolveKeystorePath(resourceLoader, keystoreLocation);
                if (resolvedPath == null) {
                    log.warn("[TLS] Keystore not found at '{}'; HTTPS connector on port {} skipped.", keystoreLocation, httpsPort);
                    return;
                }

                Connector connector = new Connector(TomcatServletWebServerFactory.DEFAULT_PROTOCOL);
                connector.setScheme("https");
                connector.setSecure(true);
                connector.setPort(httpsPort);

                Http11NioProtocol protocol = (Http11NioProtocol) connector.getProtocolHandler();
                protocol.setSSLEnabled(true);

                SSLHostConfig sslHostConfig = new SSLHostConfig();
                SSLHostConfigCertificate cert = new SSLHostConfigCertificate(sslHostConfig, SSLHostConfigCertificate.Type.RSA);
                cert.setCertificateKeystoreFile(resolvedPath);
                cert.setCertificateKeystorePassword(keystorePassword);
                cert.setCertificateKeystoreType("PKCS12");
                cert.setCertificateKeyAlias(keyAlias);
                sslHostConfig.addCertificate(cert);
                connector.addSslHostConfig(sslHostConfig);

                factory.addAdditionalTomcatConnectors(connector);
                log.info("[TLS] HTTPS connector enabled on port {} (keystore={})", httpsPort, keystoreLocation);
            } catch (Exception e) {
                log.error("[TLS] Failed to configure HTTPS connector on port {}: {}", httpsPort, e.getMessage());
            }
        };
    }

    private String resolveKeystorePath(ResourceLoader resourceLoader, String location) throws Exception {
        Resource resource = resourceLoader.getResource(location);
        if (!resource.exists()) {
            return null;
        }
        if (resource.isFile()) {
            return resource.getFile().getAbsolutePath();
        }
        // Extract classpath resource from executable JAR to a temp file for Tomcat SSLHostConfig
        Path tempKeystore = Files.createTempFile("nexprint-tls-", ".p12");
        tempKeystore.toFile().deleteOnExit();
        try (InputStream in = resource.getInputStream()) {
            Files.copy(in, tempKeystore, StandardCopyOption.REPLACE_EXISTING);
        }
        return tempKeystore.toAbsolutePath().toString();
    }
}
