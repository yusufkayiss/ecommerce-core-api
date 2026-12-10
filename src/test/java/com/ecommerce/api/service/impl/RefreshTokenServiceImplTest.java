package com.ecommerce.api.service.impl;

import com.ecommerce.api.config.JwtService;
import com.ecommerce.api.dto.response.TokenRefreshResponse;
import com.ecommerce.api.entity.Role;
import com.ecommerce.api.entity.User;
import com.ecommerce.api.exception.TokenRefreshException;
import com.ecommerce.api.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RefreshTokenServiceImplTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @Mock
    private SetOperations<String, String> setOperations;

    @Mock
    private UserRepository userRepository;

    @Mock
    private JwtService jwtService;

    private RefreshTokenServiceImpl refreshTokenService;

    @BeforeEach
    void setUp() {
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        lenient().when(redisTemplate.opsForSet()).thenReturn(setOperations);

        refreshTokenService = new RefreshTokenServiceImpl(redisTemplate, userRepository, jwtService);
        ReflectionTestUtils.setField(refreshTokenService, "refreshTokenDurationMs", 604800000L);
    }

    @Test
    @DisplayName("createRefreshToken - Kullanıcı için Redis'te TTL ile yeni refresh token üretmeli")
    void createRefreshToken_ShouldStoreTokenInRedis() {
        when(userRepository.existsById(1L)).thenReturn(true);

        String token = refreshTokenService.createRefreshToken(1L);

        assertNotNull(token);
        verify(valueOperations).set(eq("auth:refresh_token:" + token), eq("1"), eq(Duration.ofMillis(604800000L)));
        verify(setOperations).add("auth:user_tokens:1", token);
    }

    @Test
    @DisplayName("rotateRefreshToken - Eski token'ı silip yeni access ve refresh token çifti dönmeli")
    void rotateRefreshToken_ShouldRotateTokensSuccessfully() {
        String oldToken = "old-refresh-token";
        User user = User.builder()
                .id(1L)
                .email("customer@ecommerce.com")
                .role(Role.CUSTOMER)
                .build();

        when(valueOperations.get("auth:used_refresh_token:" + oldToken)).thenReturn(null);
        when(valueOperations.getAndDelete("auth:refresh_token:" + oldToken)).thenReturn("1");
        when(userRepository.findById(1L)).thenReturn(Optional.of(user));
        when(userRepository.existsById(1L)).thenReturn(true);
        when(jwtService.generateToken(anyMap(), eq(user))).thenReturn("new-jwt-access-token");

        TokenRefreshResponse response = refreshTokenService.rotateRefreshToken(oldToken);

        assertNotNull(response);
        assertEquals("new-jwt-access-token", response.getAccessToken());
        assertNotNull(response.getRefreshToken());
        assertNotEquals(oldToken, response.getRefreshToken());

        verify(valueOperations).set(eq("auth:used_refresh_token:" + oldToken), eq("1"), any(Duration.class));
        verify(setOperations).remove("auth:user_tokens:1", oldToken);
    }

    @Test
    @DisplayName("rotateRefreshToken - Kullanılmış token tekrar gönderilirse (Reuse Detection) tüm oturumları kapatmalı")
    void rotateRefreshToken_WhenReusedTokenDetected_ShouldRevokeAllUserSessions() {
        String stolenToken = "already-used-token";

        when(valueOperations.get("auth:used_refresh_token:" + stolenToken)).thenReturn("1");
        when(setOperations.members("auth:user_tokens:1")).thenReturn(Set.of("active-token-1", "active-token-2"));

        assertThrows(TokenRefreshException.class, () ->
                refreshTokenService.rotateRefreshToken(stolenToken)
        );

        verify(redisTemplate).delete("auth:refresh_token:active-token-1");
        verify(redisTemplate).delete("auth:refresh_token:active-token-2");
        verify(redisTemplate).delete("auth:user_tokens:1");
        verify(jwtService, never()).generateToken(anyMap(), any());
    }

    @Test
    @DisplayName("rotateRefreshToken - Geçersiz veya süresi dolmuş token için TokenRefreshException fırlatmalı")
    void rotateRefreshToken_WhenTokenInvalidOrExpired_ShouldThrowException() {
        when(valueOperations.get("auth:used_refresh_token:invalid-token")).thenReturn(null);
        when(valueOperations.getAndDelete("auth:refresh_token:invalid-token")).thenReturn(null);

        assertThrows(TokenRefreshException.class, () ->
                refreshTokenService.rotateRefreshToken("invalid-token")
        );
    }
}