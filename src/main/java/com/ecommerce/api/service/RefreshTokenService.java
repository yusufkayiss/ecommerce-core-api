package com.ecommerce.api.service;

import com.ecommerce.api.dto.response.TokenRefreshResponse;

public interface RefreshTokenService {
    String createRefreshToken(Long userId);
    TokenRefreshResponse rotateRefreshToken(String oldRefreshToken);
    void revokeToken(String refreshToken);
    void revokeAllUserTokens(Long userId);
}