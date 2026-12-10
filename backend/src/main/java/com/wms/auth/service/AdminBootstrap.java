package com.wms.auth.service;

import com.wms.auth.domain.User;
import com.wms.auth.repository.RoleRepository;
import com.wms.auth.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Creates the first ADMIN account on an empty database, from wms.auth.admin-username / admin-password. */
@Component
public class AdminBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrap.class);

    private final UserRepository users;
    private final RoleRepository roles;
    private final PasswordEncoder encoder;
    private final AuthProperties props;

    public AdminBootstrap(UserRepository users, RoleRepository roles, PasswordEncoder encoder, AuthProperties props) {
        this.users = users;
        this.roles = roles;
        this.encoder = encoder;
        this.props = props;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (users.count() > 0 || props.adminPassword() == null || props.adminPassword().isBlank()) {
            return;
        }
        User admin = new User();
        admin.setUsername(props.adminUsername());
        admin.setFullName("Administrator");
        admin.setPasswordHash(encoder.encode(props.adminPassword()));
        admin.getRoles().add(roles.findByCode("ADMIN").orElseThrow());
        users.save(admin);
        log.info("Created initial admin account '{}'", props.adminUsername());
    }
}
