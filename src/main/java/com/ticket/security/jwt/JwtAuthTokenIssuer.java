package com.ticket.security.jwt;

import org.springframework.stereotype.Service;

import com.ticket.security.token.IssuedAuthTokens;
import com.ticket.security.token.RedisRefreshTokenStore;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class JwtAuthTokenIssuer {
    private final JwtAccessTokenCodec jwtAccessTokenCodec;
    private final JwtProperties jwtProperties;
    private final RedisRefreshTokenStore refreshTokenStore;

    public IssuedAuthTokens issueTokens(final Long memberId, final String role) {
        final long refreshTokenExpiresIn = jwtProperties.getRefreshTokenExpirationSeconds();
        final String accessToken = jwtAccessTokenCodec.createAccessToken(memberId, role);
        final String refreshToken = refreshTokenStore.createRefreshToken(memberId, refreshTokenExpiresIn);

        return new IssuedAuthTokens(
                accessToken,
                refreshToken,
                jwtProperties.getAccessTokenExpirationSeconds(),
                refreshTokenExpiresIn,
                memberId);
    }
}
