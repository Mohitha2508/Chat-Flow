package com.chatflow.repository;

import com.chatflow.entity.Role;
import com.chatflow.entity.User;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long> {

    Optional<User> findByUsernameIgnoreCase(String username);

    Optional<User> findByEmailIgnoreCase(String email);

    boolean existsByUsernameIgnoreCase(String username);

    boolean existsByEmailIgnoreCase(String email);

    long countByRole(Role role);

    long countByLastSeenAtAfter(Instant since);

    /** Prefix match on username (uses the unique index), substring on display name. */
    @Query("""
            select u from User u
            where u.enabled = true and u.id <> :excludeId
              and (lower(u.username) like :prefix escape '!' or lower(u.displayName) like :contains escape '!')
            order by u.username asc
            """)
    Page<User> search(@Param("prefix") String prefix, @Param("contains") String contains,
                      @Param("excludeId") long excludeId, Pageable pageable);

    @Query("""
            select u from User u
            where (:q is null or lower(u.username) like :q escape '!' or lower(u.email) like :q escape '!'
                   or lower(u.displayName) like :q escape '!')
            """)
    Page<User> adminSearch(@Param("q") String q, Pageable pageable);

    List<User> findByIdIn(Collection<Long> ids);

    @Modifying
    @Query("update User u set u.lastSeenAt = :ts where u.id = :id")
    int updateLastSeen(@Param("id") long id, @Param("ts") Instant ts);
}
