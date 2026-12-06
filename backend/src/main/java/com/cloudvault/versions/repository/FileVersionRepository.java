package com.cloudvault.versions.repository;

import com.cloudvault.versions.domain.FileVersion;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface FileVersionRepository extends JpaRepository<FileVersion, UUID> {

  Optional<FileVersion> findByIdAndFileId(UUID id, UUID fileId);

  List<FileVersion> findByFileIdOrderByVersionNumberDesc(UUID fileId);

  @Query("select coalesce(max(v.versionNumber), 0) from FileVersion v where v.fileId = :fileId")
  int findMaxVersionNumber(@Param("fileId") UUID fileId);
}
