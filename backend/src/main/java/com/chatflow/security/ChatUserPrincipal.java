package com.chatflow.security;

import com.chatflow.entity.User;
import org.springframework.security.core.CredentialsContainer;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

import java.io.Serial;
import java.io.Serializable;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

/**
 * Authenticated identity stored in the HTTP session. Every server-side identity decision (REST and
 * WebSocket) uses {@link #getId()} from here; a sender id supplied by the browser is never trusted.
 * The password hash is erased after authentication, so the session never holds it.
 */
public final class ChatUserPrincipal implements UserDetails, CredentialsContainer, Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private final Long id;
    private final String username;
    private final String role;
    private final boolean enabled;
    private String passwordHash;

    public ChatUserPrincipal(User user) {
        this.id = user.getId();
        this.username = user.getUsername();
        this.role = user.getRole().name();
        this.enabled = user.isEnabled();
        this.passwordHash = user.getPasswordHash();
    }

    public Long getId() { return id; }
    public String getRole() { return role; }
    public boolean isAdmin() { return "ADMIN".equals(role); }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return List.of(new SimpleGrantedAuthority("ROLE_" + role));
    }

    @Override public String getPassword() { return passwordHash; }
    @Override public String getUsername() { return username; }
    @Override public boolean isEnabled() { return enabled; }
    @Override public boolean isAccountNonExpired() { return true; }
    @Override public boolean isAccountNonLocked() { return true; }
    @Override public boolean isCredentialsNonExpired() { return true; }

    @Override
    public void eraseCredentials() { this.passwordHash = null; }

    @Override
    public boolean equals(Object o) {
        return o instanceof ChatUserPrincipal other && Objects.equals(id, other.id);
    }

    @Override
    public int hashCode() { return Objects.hashCode(id); }

    @Override
    public String toString() { return "ChatUserPrincipal[id=" + id + ", username=" + username + "]"; }
}
