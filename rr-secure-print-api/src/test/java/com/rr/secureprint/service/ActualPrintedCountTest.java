package com.rr.secureprint.service;

import com.rr.secureprint.entity.JobStatus;
import com.rr.secureprint.entity.PrintJob;
import com.rr.secureprint.entity.PrinterEntity;
import com.rr.secureprint.entity.UserEntity;
import com.rr.secureprint.repository.PrintJobRepository;
import com.rr.secureprint.repository.PrinterRepository;
import com.rr.secureprint.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ActualPrintedCountTest {

    @Mock private PrintJobRepository printJobRepository;
    @Mock private PrinterRepository printerRepository;
    @Mock private UserRepository userRepository;
    @Mock private SpoolStorageService spoolStorageService;
    @Mock private RawSocketPrinterService rawSocketPrinterService;
    @Mock private AuditService auditService;
    @Mock private WindowsQueueService windowsQueueService;
    @Mock private SnmpMonitoringService snmpMonitoringService;

    @Test
    void shouldCountOnlyActualHardwarePrintedPagesOnPartialFailureAndRetry() {
        JobService jobService = new JobService(
                printJobRepository, printerRepository, userRepository,
                spoolStorageService, rawSocketPrinterService, windowsQueueService,
                auditService, null, snmpMonitoringService
        );

        Long userId = 42L;
        UserEntity user = new UserEntity();
        user.setId(userId);
        user.setUsername("nimal");
        user.setUserSid("S-1-5-21-100");
        user.setPrintCount(0);

        PrinterEntity printer = new PrinterEntity("TOSHIBA-3518A-HQ", "Toshiba 3518A", "192.168.1.8", 9100, "HQ", "3518A", false, true);

        UUID jobId = UUID.randomUUID();
        PrintJob job = new PrintJob(jobId, user, "S-1-5-21-100", "nimal", "Drawings.pdf",
                10, false, true, 1, 1024, "spool/test.bin", "abc", "WS-01", Instant.now().plusSeconds(3600));
        job.setStatus(JobStatus.RELEASING);

        when(printJobRepository.findById(jobId)).thenReturn(Optional.of(job));
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(printJobRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(userRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        // 1. Hardware stops after 3 physical pages (e.g. Paper Empty)
        when(snmpMonitoringService.readMarkerLifeCount(printer)).thenReturn(Optional.of(1003L));
        jobService.finalizeActualPrintedCount(jobId, userId, printer, 1000L, 10, false, "Paper Empty", "192.168.1.8");

        assertEquals(JobStatus.HELD, job.getStatus());
        assertEquals(3, job.getActualPrintedPages());
        assertEquals(3, user.getPrintCount());

        // 2. User loads paper, retries, and remaining 7 pages print out (1003 -> 1010)
        job.setStatus(JobStatus.RELEASING);
        when(snmpMonitoringService.readMarkerLifeCount(printer)).thenReturn(Optional.of(1010L));
        jobService.finalizeActualPrintedCount(jobId, userId, printer, 1003L, 10, true, null, "192.168.1.8");

        assertEquals(JobStatus.COMPLETED, job.getStatus());
        assertEquals(10, job.getActualPrintedPages());
        assertEquals(10, user.getPrintCount());
    }

    @Test
    void shouldFallbackToRemainingEstimatedPagesWhenCompletedWithZeroSnmpDelta() {
        JobService jobService = new JobService(
                printJobRepository, printerRepository, userRepository,
                spoolStorageService, rawSocketPrinterService, windowsQueueService,
                auditService, null, snmpMonitoringService
        );

        Long userId = 43L;
        UserEntity user = new UserEntity();
        user.setId(userId);
        user.setUsername("kamal");
        user.setUserSid("S-1-5-21-101");
        user.setPrintCount(3);

        PrinterEntity printer = new PrinterEntity("TOSHIBA-3518A-HQ", "Toshiba 3518A", "192.168.1.8", 9100, "HQ", "3518A", false, true);

        UUID jobId = UUID.randomUUID();
        PrintJob job = new PrintJob(jobId, user, "S-1-5-21-101", "kamal", "Report.pdf",
                10, false, true, 1, 1024, "spool/test2.bin", "def", "WS-01", Instant.now().plusSeconds(3600));
        job.setActualPrintedPages(3);
        job.setStatus(JobStatus.RELEASING);

        when(printJobRepository.findById(jobId)).thenReturn(Optional.of(job));
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(printJobRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(userRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        // Hardware SNMP counter did not advance yet even though job completed
        when(snmpMonitoringService.readMarkerLifeCount(printer)).thenReturn(Optional.of(2000L));
        jobService.finalizeActualPrintedCount(jobId, userId, printer, 2000L, 10, true, null, "192.168.1.8");

        assertEquals(JobStatus.COMPLETED, job.getStatus());
        assertEquals(10, job.getActualPrintedPages());
        assertEquals(10, user.getPrintCount());
    }
}
