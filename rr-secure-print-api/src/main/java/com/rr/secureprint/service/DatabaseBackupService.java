package com.rr.secureprint.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;

/**
 * Automated daily online backup of the H2 database into data/backups/, retaining the last 14 days.
 */
@Service
public class DatabaseBackupService {

    private static final Logger log = LoggerFactory.getLogger(DatabaseBackupService.class);
    private static final int RETAIN_DAYS = 14;

    private final DataSource dataSource;

    public DatabaseBackupService(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Scheduled(cron = "0 0 2 * * *")
    public void runDailyBackup() {
        try (Connection conn = dataSource.getConnection()) {
            String url = conn.getMetaData().getURL();
            if (url == null || !url.toLowerCase().contains(":h2:")) {
                return;
            }
            Path backupDir = Paths.get("data", "backups");
            Files.createDirectories(backupDir);
            Path target = backupDir.resolve("nexprint_" + LocalDate.now() + ".zip").toAbsolutePath();
            String safePath = target.toString().replace("\\", "/").replace("'", "''");
            try (Statement st = conn.createStatement()) {
                st.execute("BACKUP TO '" + safePath + "'");
            }
            log.info("[BACKUP] Daily H2 database backup saved: {}", target);
            pruneOldBackups(backupDir);
        } catch (Exception ex) {
            log.warn("[BACKUP] Daily database backup failed: {}", ex.getMessage());
        }
    }

    private void pruneOldBackups(Path backupDir) {
        try (var stream = Files.list(backupDir)) {
            List<Path> files = stream
                    .filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".zip"))
                    .sorted(Comparator.comparing(Path::getFileName).reversed())
                    .toList();
            for (int i = RETAIN_DAYS; i < files.size(); i++) {
                Files.deleteIfExists(files.get(i));
            }
        } catch (Exception ignored) {}
    }
}
