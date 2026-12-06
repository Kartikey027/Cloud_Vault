package com.cloudvault.sharing.repository;

import com.cloudvault.sharing.domain.Share;
import com.cloudvault.sharing.domain.ShareResourceType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Share rows. Unlike the drive entities this has no soft-delete restriction: revoked shares are
 * still rows, so a repeated revoke can be answered idempotently.
 */
public interface ShareRepository extends JpaRepository<Share, UUID> {

  Optional<Share> findByTokenHash(String tokenHash);

  Optional<Share> findByIdAndCreatorId(UUID id, UUID creatorId);

  Optional<Share> findByResourceTypeAndResourceIdAndRecipientEmailAndRevokedAtIsNull(
      ShareResourceType resourceType, UUID resourceId, String recipientEmail);

  List<Share> findByResourceTypeAndResourceIdAndCreatorIdOrderByCreatedAtDesc(
      ShareResourceType resourceType, UUID resourceId, UUID creatorId);
}
