package com.cloudvault.upload.repository;

import com.cloudvault.upload.domain.UploadSession;
import com.cloudvault.upload.domain.UploadState;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UploadSessionRepository extends JpaRepository<UploadSession, UUID> {

  Optional<UploadSession> findByIdAndUserId(UUID id, UUID userId);

  /**
   * Loads the session with {@code SELECT … FOR UPDATE}. Every state transition takes this lock, so
   * completion, abort and expiry cannot interleave.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select s from UploadSession s where s.id = :id and s.userId = :userId")
  Optional<UploadSession> findForUpdate(@Param("id") UUID id, @Param("userId") UUID userId);

  long countByUserIdAndState(UUID userId, UploadState state);

  /** Sessions that still hold a reservation: ACTIVE and not yet past their expiry. */
  long countByUserIdAndStateAndExpiresAtAfter(UUID userId, UploadState state, Instant now);
}
