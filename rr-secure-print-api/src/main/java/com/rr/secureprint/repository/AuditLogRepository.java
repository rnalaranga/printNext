package com.rr.secureprint.repository;

import com.rr.secureprint.entity.AuditLog;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface AuditLogRepository extends JpaRepository<AuditLog, Long>, JpaSpecificationExecutor<AuditLog> {

    List<AuditLog> findTop100ByOrderByTimestampDesc();

    Page<AuditLog> findAllByOrderByTimestampDesc(Pageable pageable);

    List<AuditLog> findTop100ByUsernameOrderByTimestampDesc(String username);

    @Query("SELECT DISTINCT a.eventType FROM AuditLog a WHERE a.eventType IS NOT NULL ORDER BY a.eventType ASC")
    List<String> findDistinctEventTypes();
}
