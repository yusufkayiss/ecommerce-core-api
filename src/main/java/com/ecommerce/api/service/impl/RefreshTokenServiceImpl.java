package com.ecommerce.api.service.impl;

import com.ecommerce.api.config.JwtService;
import com.ecommerce.api.dto.response.TokenRefreshResponse;
import com.ecommerce.api.entity.User;
import com.ecommerce.api.exception.ResourceNotFoundException;
import com.ecommerce.api.exception.TokenRefreshException;
import com.ecommerce.api.repository.UserRepository;
import com.ecommerce.api.service.RefreshTokenService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class RefreshTokenServiceImpl implements RefreshTokenService {

    private static final String TOKEN_PREFIX = "auth:refresh_token:";
    private static final String USED_TOKEN_PREFIX = "auth:used_refresh_token:";
    private static final String USER_TOKENS_PREFIX = "auth:user_tokens:";

    @Value("${application.security.jwt.refresh-token.expiration:604800000}")
    private Long refreshTokenDurationMs;

    private final StringRedisTemplate redisTemplate;
    private final UserRepository userRepository;
    private final JwtService jwtService;

    @Override
    public String createRefreshToken(Long userId) {
        if (!userRepository.existsById(userId)) {
            throw new ResourceNotFoundException("Kullanıcı bulunamadı: " + userId);
        }

        String token = UUID.randomUUID().toString();
        Duration ttl = Duration.ofMillis(refreshTokenDurationMs);

        redisTemplate.opsForValue().set(TOKEN_PREFIX + token, String.valueOf(userId), ttl);
        redisTemplate.opsForSet().add(USER_TOKENS_PREFIX + userId, token);
        redisTemplate.expire(USER_TOKENS_PREFIX + userId, ttl);

        return token;
    }

    @Override
    public TokenRefreshResponse rotateRefreshToken(String oldRefreshToken) {
        String tokenKey = TOKEN_PREFIX + oldRefreshToken;
        String usedKey = USED_TOKEN_PREFIX + oldRefreshToken;

        // 1. Reuse Detection: Daha önce rotasyona girmiş eski token tekrar kullanılıyorsa tüm oturumları kapat
        String compromisedUserId = redisTemplate.opsForValue().get(usedKey);
        if (compromisedUserId != null) {
            log.warn("SECURITY ALERT: Refresh token reuse detected for userId={}. Revoking all sessions.", compromisedUserId);
            revokeAllUserTokens(Long.parseLong(compromisedUserId));
            throw new TokenRefreshException("Güvenlik ihlali tespit edildi: Kullanılmış refresh token tekrar gönderildi. Tüm oturumlar sonlandırıldı.");
        }

        // 2. Atomik olarak aktif token'ı al ve sil (tek kullanımlık rotasyon)
        String userIdStr = redisTemplate.opsForValue().getAndDelete(tokenKey);
        if (userIdStr == null) {
            throw new TokenRefreshException("Geçersiz veya süresi dolmuş refresh token. Lütfen tekrar giriş yapın.");
        }

        Long userId = Long.parseLong(userIdStr);
        Duration ttl = Duration.ofMillis(refreshTokenDurationMs);

        // Eski token'ı kara listeye (used) al ve kullanıcının aktif setinden çıkar
        redisTemplate.opsForValue().set(usedKey, userIdStr, ttl);
        redisTemplate.opsForSet().remove(USER_TOKENS_PREFIX + userId, oldRefreshToken);

        // 3. Yeni Access Token + Yeni Refresh Token üret
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Kullanıcı bulunamadı: " + userId));

        Map<String, Object> extraClaims = new HashMap<>();
        extraClaims.put("userId", user.getId());
        if (user.getRole() != null) {
            extraClaims.put("role", user.getRole().name());
        }

        String newAccessToken = jwtService.generateToken(extraClaims, user);
        String newRefreshToken = createRefreshToken(userId);

        return TokenRefreshResponse.builder()
                .accessToken(newAccessToken)
                .refreshToken(newRefreshToken)
                .build();
    }

    @Override
    public void revokeToken(String refreshToken) {
        String userIdStr = redisTemplate.opsForValue().getAndDelete(TOKEN_PREFIX + refreshToken);
        if (userIdStr != null) {
            redisTemplate.opsForSet().remove(USER_TOKENS_PREFIX + userIdStr, refreshToken);
        }
    }

    @Override
    public void revokeAllUserTokens(Long userId) {
        String userSetKey = USER_TOKENS_PREFIX + userId;
        Set<String> tokens = redisTemplate.opsForSet().members(userSetKey);
        if (tokens != null && !tokens.isEmpty()) {
            for (String token : tokens) {
                redisTemplate.delete(TOKEN_PREFIX + token);
            }
        }
        redisTemplate.delete(userSetKey);
    }
}