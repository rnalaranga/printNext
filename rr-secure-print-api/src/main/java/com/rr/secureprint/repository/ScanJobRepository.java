package com.rr.secureprint.repository;

import com.rr.secureprint.entity.ScanJobEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface ScanJobRepository extends JpaRepository<ScanJobEntity, Long>, JpaSpecificationExecutor<ScanJobEntity> {

    List<ScanJobEntity> findTop50ByOrderByCompletedAtDesc();

    List<ScanJobEntity> findByUsernameOrderByCompletedAtDesc(String username);

    long countByUsername(String username);

    boolean existsByPrinterIpAndFileName(String printerIp, String fileName);

    Page<ScanJobEntity> findAllByOrderByCompletedAtDesc(Pageable pageable);

    @Query("SELECT DISTINCT s.printerName FROM ScanJobEntity s WHERE s.printerName IS NOT NULL AND TRIM(s.printerName) <> '' ORDER BY s.printerName")
    List<String> findDistinctPrinterNames();

    @Query("SELECT DISTINCT UPPER(s.status) FROM ScanJobEntity s WHERE s.status IS NOT NULL AND TRIM(s.status) <> '' ORDER BY UPPER(s.status)")
    List<String> findDistinctStatuses();
}
