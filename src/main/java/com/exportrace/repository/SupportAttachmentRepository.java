package com.exportrace.repository;

import com.exportrace.entity.SupportAttachment;
import com.exportrace.entity.enums.JiraSyncStatus;
import com.exportrace.entity.enums.SupportEntityType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface SupportAttachmentRepository extends JpaRepository<SupportAttachment, Long> {

    List<SupportAttachment> findByEntityTypeAndEntityIdOrderByCreatedAtAsc(
            SupportEntityType entityType, Long entityId);

    Optional<SupportAttachment> findByIdAndEntityTypeAndEntityId(
            Long id, SupportEntityType entityType, Long entityId);

    Optional<SupportAttachment> findByEntityTypeAndEntityIdAndSha256(
            SupportEntityType entityType, Long entityId, String sha256);

    long countByEntityTypeAndEntityId(SupportEntityType entityType, Long entityId);

    List<SupportAttachment> findBySyncStatusInAndJiraIssueKeyIsNotNull(
            Collection<JiraSyncStatus> statuses);
}
