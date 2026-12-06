package com.cloudvault.drive.repository;

import com.cloudvault.drive.domain.File;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * File lookups. Soft-deleted rows are excluded by the entity's {@code @SQLRestriction}, so every
 * method here sees live rows only.
 */
public interface FileRepository extends JpaRepository<File, UUID> {

  Optional<File> findByIdAndOwnerId(UUID id, UUID ownerId);
}
