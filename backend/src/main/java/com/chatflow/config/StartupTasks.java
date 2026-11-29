package com.chatflow.config;

import com.chatflow.entity.Role;
import com.chatflow.entity.User;
import com.chatflow.repository.UserRepository;
import com.chatflow.repository.UserSessionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.util.Locale;

/**
 * On startup: close connection-audit rows left open by a previous process, and optionally bootstrap the
 * first platform admin from CHATFLOW_ADMIN_USERNAME / CHATFLOW_ADMIN_EMAIL / CHATFLOW_ADMIN_PASSWORD.
 * No credentials are hard-coded anywhere.
 */
@Component
public class StartupTasks implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(StartupTasks.class);

    private final UserRepository users;
    private final UserSessionRepository userSessions;
    private final PasswordEncoder encoder;
    private final ChatFlowProperties props;

    public StartupTasks(UserRepository users, UserSessionRepository userSessions, PasswordEncoder encoder,
                        ChatFlowProperties props) {
        this.users = users;
        this.userSessions = userSessions;
        this.encoder = encoder;
        this.props = props;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        int closed = userSessions.closeDangling(Instant.now());
        if (closed > 0) log.info("Closed {} stale connection audit record(s) from a previous run", closed);

        ChatFlowProperties.Admin admin = props.admin();
        if (admin == null || !StringUtils.hasText(admin.username()) || !StringUtils.hasText(admin.password())) return;
        if (users.findByUsernameIgnoreCase(admin.username()).isPresent()) return;
        if (admin.password().length() < 10) {
            log.warn("CHATFLOW_ADMIN_PASSWORD must be at least 10 characters; admin bootstrap skipped");
            return;
        }
        User u = new User();
        u.setUsername(admin.username().strip());
        u.setEmail(StringUtils.hasText(admin.email()) ? admin.email().strip().toLowerCase(Locale.ROOT)
                : admin.username().strip().toLowerCase(Locale.ROOT) + "@chatflow.local");
        u.setDisplayName("Administrator");
        u.setPasswordHash(encoder.encode(admin.password()));
        u.setRole(Role.ADMIN);
        users.save(u);
        log.info("Bootstrapped platform admin account '{}'", u.getUsername());
    }
}
