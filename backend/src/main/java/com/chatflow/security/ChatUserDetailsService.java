package com.chatflow.security;

import com.chatflow.repository.UserRepository;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Loads a user by username or e-mail (case-insensitive) for Spring Security. */
@Service
public class ChatUserDetailsService implements UserDetailsService {

    private final UserRepository users;

    public ChatUserDetailsService(UserRepository users) {
        this.users = users;
    }

    @Override
    @Transactional(readOnly = true)
    public UserDetails loadUserByUsername(String identifier) {
        String id = identifier == null ? "" : identifier.strip();
        return (id.contains("@") ? users.findByEmailIgnoreCase(id) : users.findByUsernameIgnoreCase(id))
                .map(ChatUserPrincipal::new)
                .orElseThrow(() -> new UsernameNotFoundException("not found"));
    }
}
