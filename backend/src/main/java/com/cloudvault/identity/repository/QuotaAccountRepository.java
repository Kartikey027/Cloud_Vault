package com.cloudvault.identity.repository;

import com.cloudvault.identity.domain.QuotaAccount;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface QuotaAccountRepository extends JpaRepository<QuotaAccount, UUID> {}
