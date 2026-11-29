package com.chatflow.service;

import com.chatflow.dto.AuthDtos.RegisterRequest;
import com.chatflow.entity.User;
import com.chatflow.exception.ApiException;
import com.chatflow.repository.UserRepository;
import com.chatflow.websocket.PresenceManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class UserServiceTest {

    @Mock UserRepository users;
    @Mock DtoMapper mapper;
    @Mock PresenceManager presence;
    PasswordEncoder encoder = new BCryptPasswordEncoder(4);
    UserService service;

    @BeforeEach
    void setUp() {
        service = new UserService(users, encoder, mapper, presence);
    }

    @Test
    void registerHashesPasswordAndNormalisesEmail() {
        when(users.saveAndFlush(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        service.register(new RegisterRequest("alice", " Alice@Example.COM ", "Secret123", "Secret123", null));

        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(users).saveAndFlush(saved.capture());
        User u = saved.getValue();
        assertThat(u.getEmail()).isEqualTo("alice@example.com");
        assertThat(u.getDisplayName()).isEqualTo("alice");
        assertThat(u.getPasswordHash()).isNotEqualTo("Secret123");
        assertThat(encoder.matches("Secret123", u.getPasswordHash())).isTrue();
    }

    @Test
    void registerRejectsMismatchedPasswords() {
        assertThatThrownBy(() -> service.register(new RegisterRequest("bob", "b@x.io", "Secret123", "Other1234", null)))
                .isInstanceOf(ApiException.class).extracting("code").isEqualTo("PASSWORD_MISMATCH");
        verify(users, never()).saveAndFlush(any());
    }

    @Test
    void registerRejectsTakenUsername() {
        when(users.existsByUsernameIgnoreCase("bob")).thenReturn(true);
        assertThatThrownBy(() -> service.register(new RegisterRequest("bob", "b@x.io", "Secret123", "Secret123", null)))
                .isInstanceOf(ApiException.class).extracting("code").isEqualTo("USERNAME_TAKEN");
    }

    @Test
    void changePasswordVerifiesCurrentPassword() {
        User u = new User();
        u.setPasswordHash(encoder.encode("OldPass123"));
        when(users.findById(1L)).thenReturn(Optional.of(u));
        assertThatThrownBy(() -> service.changePassword(1L, "wrong", "NewPass123"))
                .isInstanceOf(ApiException.class).extracting("code").isEqualTo("WRONG_PASSWORD");
        service.changePassword(1L, "OldPass123", "NewPass123");
        assertThat(encoder.matches("NewPass123", u.getPasswordHash())).isTrue();
    }
}
