package com.cloudvault.drive.repository;

import com.cloudvault.drive.domain.Folder;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Folder lookups. Soft-deleted rows are excluded by the entity's {@code @SQLRestriction}, so every
 * method here sees live rows only.
 */
public interface FolderRepository extends JpaRepository<Folder, UUID> {

  Optional<Folder> findByIdAndOwnerId(UUID id, UUID ownerId);

  boolean existsByOwnerIdAndParentIdIsNullAndNormalizedName(UUID ownerId, String normalizedName);

  boolean existsByOwnerIdAndParentIdAndNormalizedName(
      UUID ownerId, UUID parentId, String normalizedName);

  boolean existsByOwnerIdAndParentIdIsNullAndNormalizedNameAndIdNot(
      UUID ownerId, String normalizedName, UUID id);

  boolean existsByOwnerIdAndParentIdAndNormalizedNameAndIdNot(
      UUID ownerId, UUID parentId, String normalizedName, UUID id);
}
