package com.cloudvault.identity.service;

import com.cloudvault.common.ApiException;
import com.cloudvault.identity.domain.QuotaAccount;
import com.cloudvault.identity.domain.User;
import com.cloudvault.identity.dto.MeResponse;
import com.cloudvault.identity.repository.QuotaAccountRepository;
import com.cloudvault.identity.repository.UserRepository;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ProfileService {

  private final UserRepository users;
  private final QuotaAccountRepository quotas;

  public ProfileService(UserRepository users, QuotaAccountRepository quotas) {
    this.users = users;
    this.quotas = quotas;
  }

  @Transactional(readOnly = true)
  public MeResponse getProfile(UUID userId) {
    User user = users.findById(userId)
        .orElseThrow(() -> ApiException.notFound("The account no longer exists."));
    QuotaAccount quota = quotas.findById(userId)
        .orElseThrow(() -> ApiException.notFound("The quota account no longer exists."));
    return MeResponse.of(user, quota);
  }
}
