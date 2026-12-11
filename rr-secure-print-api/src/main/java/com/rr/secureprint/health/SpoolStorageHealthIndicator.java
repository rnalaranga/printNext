package com.rr.secureprint.health;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.health.AbstractHealthIndicator;
import org.springframework.boot.actuate.health.Health;
import org.springframework.stereotype.Component;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

@Component("spoolStorage")
public class SpoolStorageHealthIndicator extends AbstractHealthIndicator {

    private static final long MIN_FREE_BYTES = 100L * 1024L * 1024L; // 100 MB

    @Value("${app.spool.storage-dir:spool_data}")
    private String storageDir;

    @Override
    protected void doHealthCheck(Health.Builder builder) {
        Path path = Path.of(storageDir).toAbsolutePath();
        File dir = path.toFile();
        if (!dir.exists()) {
            dir.mkdirs();
        }
        boolean writable = Files.isDirectory(path) && Files.isWritable(path);
        long freeBytes = dir.getUsableSpace();
        long totalBytes = dir.getTotalSpace();

        builder.withDetail("path", path.toString())
                .withDetail("writable", writable)
                .withDetail("freeMb", freeBytes / (1024 * 1024))
                .withDetail("totalMb", totalBytes / (1024 * 1024));

        if (!writable || freeBytes < MIN_FREE_BYTES) {
            builder.down().withDetail("reason", !writable ? "Spool directory not writable" : "Low disk space (<100 MB)");
        } else {
            builder.up();
        }
    }
}
