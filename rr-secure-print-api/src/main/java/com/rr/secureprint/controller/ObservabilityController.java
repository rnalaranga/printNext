package com.rr.secureprint.controller;

import com.rr.secureprint.entity.JobStatus;
import com.rr.secureprint.entity.PrintJob;
import com.rr.secureprint.repository.PrintJobRepository;
import com.rr.secureprint.repository.PrinterRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.File;
import java.lang.management.ManagementFactory;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/admin/observability")
public class ObservabilityController {

    private final PrintJobRepository printJobRepository;
    private final PrinterRepository printerRepository;

    @Value("${app.spool.storage-dir:spool_data}")
    private String storageDir;

    public ObservabilityController(PrintJobRepository printJobRepository, PrinterRepository printerRepository) {
        this.printJobRepository = printJobRepository;
        this.printerRepository = printerRepository;
    }

    @GetMapping
    public ResponseEntity<Map<String, Object>> getObservabilitySummary() {
        List<PrintJob> allJobs = printJobRepository.findAll();

        long held = 0, releasing = 0, completed = 0, failed = 0, cancelled = 0;
        long totalEstimatedCompletedPages = 0;
        long totalActualPrintedPages = 0;
        long hardwareVerifiedJobs = 0;

        for (PrintJob job : allJobs) {
            JobStatus st = job.getStatus();
            if (st == JobStatus.HELD) held++;
            else if (st == JobStatus.RELEASING) releasing++;
            else if (st == JobStatus.COMPLETED) {
                completed++;
                totalEstimatedCompletedPages += (long) Math.max(1, job.getPageCount()) * Math.max(1, job.getCopies());
            } else if (st == JobStatus.FAILED) failed++;
            else if (st == JobStatus.CANCELLED) cancelled++;

            if (job.getActualPrintedPages() != null) {
                totalActualPrintedPages += job.getActualPrintedPages();
            }
            if (job.getPreReleaseLifeCount() != null && job.getPostReleaseLifeCount() != null) {
                hardwareVerifiedJobs++;
            }
        }

        Runtime rt = Runtime.getRuntime();
        long usedMemMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);
        long maxMemMb = rt.maxMemory() / (1024 * 1024);
        long uptimeSeconds = ManagementFactory.getRuntimeMXBean().getUptime() / 1000L;

        File spoolDir = new File(storageDir);
        long spoolFreeMb = spoolDir.exists() ? spoolDir.getUsableSpace() / (1024 * 1024) : 0;
        File[] spoolFiles = spoolDir.exists() ? spoolDir.listFiles() : null;

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("uptimeSeconds", uptimeSeconds);
        summary.put("heapUsedMb", usedMemMb);
        summary.put("heapMaxMb", maxMemMb);
        summary.put("activePrinters", printerRepository.findByIsActiveTrue().size());
        summary.put("spoolFreeMb", spoolFreeMb);
        summary.put("spoolFileCount", spoolFiles != null ? spoolFiles.length : 0);
        summary.put("jobs", Map.of(
                "total", allJobs.size(),
                "held", held,
                "releasing", releasing,
                "completed", completed,
                "failed", failed,
                "cancelled", cancelled
        ));
        summary.put("printingAccounting", Map.of(
                "totalActualPrintedPages", totalActualPrintedPages,
                "totalEstimatedCompletedPages", totalEstimatedCompletedPages,
                "hardwareVerifiedJobs", hardwareVerifiedJobs
        ));

        return ResponseEntity.ok(summary);
    }
}
