package com.rr.secureprint.health;

import com.rr.secureprint.entity.JobStatus;
import com.rr.secureprint.repository.PrintJobRepository;
import com.rr.secureprint.repository.PrinterRepository;
import org.springframework.boot.actuate.health.AbstractHealthIndicator;
import org.springframework.boot.actuate.health.Health;
import org.springframework.stereotype.Component;

@Component("printFleet")
public class PrintFleetHealthIndicator extends AbstractHealthIndicator {

    private final PrinterRepository printerRepository;
    private final PrintJobRepository printJobRepository;

    public PrintFleetHealthIndicator(PrinterRepository printerRepository, PrintJobRepository printJobRepository) {
        this.printerRepository = printerRepository;
        this.printJobRepository = printJobRepository;
    }

    @Override
    protected void doHealthCheck(Health.Builder builder) {
        long activePrinters = printerRepository.findByIsActiveTrue().size();
        long heldJobs = printJobRepository.findByStatusOrderBySubmittedAtDesc(JobStatus.HELD).size();
        long releasingJobs = printJobRepository.findByStatusOrderBySubmittedAtDesc(JobStatus.RELEASING).size();
        long failedJobs = printJobRepository.findByStatusOrderBySubmittedAtDesc(JobStatus.FAILED).size();

        builder.up()
                .withDetail("activePrinters", activePrinters)
                .withDetail("heldJobs", heldJobs)
                .withDetail("releasingJobs", releasingJobs)
                .withDetail("failedJobs", failedJobs);
    }
}
