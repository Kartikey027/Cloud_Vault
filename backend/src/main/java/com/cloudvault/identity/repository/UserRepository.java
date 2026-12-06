package com.cloudvault.identity.repository;

import com.cloudvault.identity.domain.User;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserRepository extends JpaRepository<User, UUID> {

  @Query("select u from User u where lower(u.email) = lower(:email)")
  Optional<User> findByEmail(@Param("email") String email);

  @Query("select case when count(u) > 0 then true else false end from User u where lower(u.email) = lower(:email)")
  boolean existsByEmail(@Param("email") String email);
}
