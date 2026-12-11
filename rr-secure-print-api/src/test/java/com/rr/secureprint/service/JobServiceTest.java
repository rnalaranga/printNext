package com.rr.secureprint.service;

import com.rr.secureprint.dto.ReleaseResponse;
import com.rr.secureprint.entity.JobStatus;
import com.rr.secureprint.entity.PrintJob;
import com.rr.secureprint.entity.PrinterEntity;
import com.rr.secureprint.entity.UserEntity;
import com.rr.secureprint.exception.JobConcurrencyException;
import com.rr.secureprint.repository.PrintJobRepository;
import com.rr.secureprint.repository.PrinterRepository;
import com.rr.secureprint.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class JobServiceTest {

    @Mock
    private PrintJobRepository printJobRepository;

    @Mock
    private PrinterRepository printerRepository;

    @Mock
    private UserRepository userRepository;

    private AuditService fakeAuditService;
    private SpoolStorageService fakeSpoolStorageService;
    private RawSocketPrinterService fakePrinterService;
    private JobService jobService;

    private UserEntity authorizedUser;
    private UserEntity attackerUser;
    private PrintJob heldJob;
    private PrinterEntity defaultPrinter;

    @BeforeEach
    void setUp() {
        // Safe concrete fakes to avoid JDK 25 dynamic agent bytecode modifications
        fakeSpoolStorageService = new SpoolStorageService() {
            @Override
            public byte[] readAndVerifySpoolData(String filePath, String expectedSha256) {
                return new byte[]{1, 2, 3, 4};
            }
            @Override
            public boolean deleteSpoolFile(String filePath) {
                return true;
            }
        };

        fakePrinterService = new RawSocketPrinterService() {
            @Override
            public PrintTransmissionResult transmitSpoolData(PrinterEntity printer, byte[] spoolData, String jobSummary) {
                return new PrintTransmissionResult(true, true, "Simulated transmission successful");
            }
        };

        fakeAuditService = new AuditService(null) {
            @Override
            public com.rr.secureprint.entity.AuditLog logEvent(String eventType, String userSid, String username, UUID jobId,
                                                               String printerCode, String ipAddress, String actionDetails, String status) {
                return null;
            }
        };

        jobService = new JobService(printJobRepository, printerRepository, userRepository, fakeSpoolStorageService, fakePrinterService, new WindowsQueueService(), fakeAuditService);

        authorizedUser = new UserEntity("jdoe", "John Doe", "S-1-5-21-1001", "hash", "BADGE-1", "jdoe@rr.local", "Engineering", "USER");
        attackerUser = new UserEntity("mallory", "Mallory", "S-1-5-21-9999", "hash", "BADGE-9", "mallory@rr.local", "Sales", "USER");

        heldJob = new PrintJob(
                UUID.randomUUID(),
                authorizedUser,
                authorizedUser.getUserSid(),
                authorizedUser.getUsername(),
                "Structural-Calculation.pdf",
                5,
                false,
                true,
                1,
                1024L,
                "spool_data/job.bin",
                "checksum",
                "WS-01",
                Instant.now().plusSeconds(3600)
        );

        defaultPrinter = new PrinterEntity("TOSHIBA-3518A-HQ", "Toshiba e-STUDIO 3518A", "192.168.1.150", 9100, "HQ", "3518A", false, true);
    }

    @Test
    void shouldReleaseJobSuccessfullyWhenAuthorized() {
        when(printJobRepository.findById(heldJob.getId())).thenReturn(Optional.of(heldJob));
        when(printJobRepository.atomicTransitionStatus(heldJob.getId(), JobStatus.HELD, JobStatus.RELEASING)).thenReturn(1);
        when(printerRepository.findByPrinterCode(any())).thenReturn(Optional.of(defaultPrinter));

        ReleaseResponse response = jobService.releaseJob(heldJob.getId(), "TOSHIBA-3518A-HQ", authorizedUser, "127.0.0.1");

        assertTrue(response.success());
        assertTrue(response.simulated());
        assertEquals(heldJob.getId(), response.jobId());
        verify(printJobRepository).save(heldJob);
        assertEquals(JobStatus.COMPLETED, heldJob.getStatus());
    }

    @Test
    void shouldRejectReleaseWhenAttemptedByUnauthorizedUser() {
        when(printJobRepository.atomicTransitionStatus(heldJob.getId(), JobStatus.HELD, JobStatus.RELEASING)).thenReturn(1);
        when(printJobRepository.findById(heldJob.getId())).thenReturn(Optional.of(heldJob));

        assertThrows(SecurityException.class, () -> {
            jobService.releaseJob(heldJob.getId(), "TOSHIBA-3518A-HQ", attackerUser, "127.0.0.1");
        });
    }

    @Test
    void shouldThrowConcurrencyExceptionWhenJobAlreadyReleasing() {
        // Atomic transition returns 0 -> another thread won the race
        when(printJobRepository.atomicTransitionStatus(heldJob.getId(), JobStatus.HELD, JobStatus.RELEASING)).thenReturn(0);

        assertThrows(JobConcurrencyException.class, () -> {
            jobService.releaseJob(heldJob.getId(), "TOSHIBA-3518A-HQ", authorizedUser, "127.0.0.1");
        });
    }

    @Test
    void shouldCancelJobSuccessfullyAndPurgeSpool() {
        when(printJobRepository.findById(heldJob.getId())).thenReturn(Optional.of(heldJob));
        when(printJobRepository.atomicTransitionStatus(heldJob.getId(), JobStatus.HELD, JobStatus.CANCELLED)).thenReturn(1);

        jobService.cancelJob(heldJob.getId(), authorizedUser, "127.0.0.1");

        verify(printJobRepository).atomicTransitionStatus(heldJob.getId(), JobStatus.HELD, JobStatus.CANCELLED);
    }

    @Test
    void shouldBlockReleaseWhenPrinterReportsPaperEmpty() {
        SnmpMonitoringService mockSnmp = mock(SnmpMonitoringService.class);
        when(mockSnmp.checkPrinterHardwareReadiness(any(), any())).thenReturn(
                SnmpMonitoringService.HardwareReadiness.notReady("Paper Empty in Drawer2. Please load paper and tap Print again.", "PAPER_EMPTY", java.util.List.of("Paper Empty in Drawer2"))
        );

        JobService snmpJobService = new JobService(printJobRepository, printerRepository, userRepository,
                fakeSpoolStorageService, fakePrinterService, new WindowsQueueService(), fakeAuditService, null, mockSnmp);

        when(printJobRepository.findById(heldJob.getId())).thenReturn(Optional.of(heldJob));
        when(printJobRepository.atomicTransitionStatus(heldJob.getId(), JobStatus.HELD, JobStatus.RELEASING)).thenReturn(1);
        when(printerRepository.findByPrinterCode(any())).thenReturn(Optional.of(defaultPrinter));

        ReleaseResponse response = snmpJobService.releaseJob(heldJob.getId(), "TOSHIBA-3518A-HQ", authorizedUser, "127.0.0.1");

        assertFalse(response.success());
        assertTrue(response.message().contains("Paper Empty in Drawer2"));
        // Verified job kept in HELD state
        assertEquals(JobStatus.HELD, heldJob.getStatus());
        verify(printJobRepository).save(heldJob);
    }

    @Test
    void shouldAdaptVariableLengthPclXlMediaSizeAndDrawer() {
        byte[] prefix = "12345678901234567890123456789012345678901234567890".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
        byte[] pcl = new byte[]{
                (byte) 0xC8, (byte) 0xC1, 0x06, 0x00, 'J', 'I', 'S', ' ', 'B', '4', (byte) 0xF8, 0x25,
                (byte) 0xC0, 0x01, (byte) 0xF8, 0x26, 0x43
        };
        byte[] input = new byte[prefix.length + pcl.length];
        System.arraycopy(prefix, 0, input, 0, prefix.length);
        System.arraycopy(pcl, 0, input, prefix.length, pcl.length);

        byte[] adapted = jobService.adaptSpoolForDrawerAndSize(input, "DRAWER1", "A4");

        // Expect "JIS B4" (len 6) shrunk to "A4" (len 2) and MediaSource set to 0x04
        assertEquals(input.length - 4, adapted.length);
        int idx = prefix.length;
        assertEquals((byte) 0xC8, adapted[idx]);
        assertEquals((byte) 0xC1, adapted[idx + 1]);
        assertEquals(0x02, adapted[idx + 2]);
        assertEquals(0x00, adapted[idx + 3]);
        assertEquals('A', adapted[idx + 4]);
        assertEquals('4', adapted[idx + 5]);
        assertEquals((byte) 0xF8, adapted[idx + 6]);
        assertEquals(0x25, adapted[idx + 7]);
        assertEquals((byte) 0xC0, adapted[idx + 8]);
        assertEquals(0x04, adapted[idx + 9]);
        assertEquals((byte) 0xF8, adapted[idx + 10]);
        assertEquals(0x26, adapted[idx + 11]);
        assertEquals(0x43, adapted[idx + 12]);
    }

    @Test
    void shouldClearSuspendedBlockerJobsBeforeReleasingToToshiba() {
        ToshibaEwbService mockEwb = mock(ToshibaEwbService.class);
        when(mockEwb.cancelSuspendedPrintJobs(eq("192.168.1.150"), any(), any())).thenReturn(1);

        JobService ewbJobService = new JobService(printJobRepository, printerRepository, userRepository,
                fakeSpoolStorageService, fakePrinterService, new WindowsQueueService(), fakeAuditService, mockEwb, null);

        when(printJobRepository.findById(heldJob.getId())).thenReturn(Optional.of(heldJob));
        when(printJobRepository.atomicTransitionStatus(heldJob.getId(), JobStatus.HELD, JobStatus.RELEASING)).thenReturn(1);
        when(printerRepository.findByPrinterCode(any())).thenReturn(Optional.of(defaultPrinter));

        ReleaseResponse response = ewbJobService.releaseJob(heldJob.getId(), "TOSHIBA-3518A-HQ", authorizedUser, "127.0.0.1", "DRAWER1", "A4");

        assertTrue(response.success());
        verify(mockEwb).cancelSuspendedPrintJobs(eq("192.168.1.150"), any(), any());
    }
}