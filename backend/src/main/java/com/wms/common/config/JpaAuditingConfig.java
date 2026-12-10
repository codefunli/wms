package com.wms.common.config;

import com.wms.auth.service.CurrentUser;
import java.util.Optional;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.domain.AuditorAware;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;

@Configuration
@EnableJpaAuditing(auditorAwareRef = "auditorAware")
public class JpaAuditingConfig {

    /** created_by / updated_by hold the id of the authenticated user, or stay NULL for system jobs. */
    @Bean
    public AuditorAware<Long> auditorAware() {
        return () -> Optional.ofNullable(CurrentUser.idOrNull());
    }
}
