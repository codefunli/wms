package com.wms.auth.repository;

import com.wms.auth.domain.User;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UserRepository extends JpaRepository<User, Long> {

    @EntityGraph(attributePaths = {"roles", "roles.permissions", "warehouseIds"})
    Optional<User> findWithAuthoritiesByUsername(String username);

    @EntityGraph(attributePaths = {"roles", "roles.permissions", "warehouseIds"})
    Optional<User> findWithAuthoritiesById(Long id);

    @EntityGraph(attributePaths = {"roles", "warehouseIds"})
    List<User> findByIdIn(Collection<Long> ids);

    boolean existsByUsernameIgnoreCase(String username);
}
