package com.wms.auth.repository;

import com.wms.auth.domain.User;
import java.util.Optional;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UserRepository extends JpaRepository<User, Long> {

    @EntityGraph(attributePaths = {"roles", "roles.permissions", "warehouseIds"})
    Optional<User> findWithAuthoritiesByUsername(String username);

    @EntityGraph(attributePaths = {"roles", "roles.permissions", "warehouseIds"})
    Optional<User> findWithAuthoritiesById(Long id);
}
