package com.ticket.security.jwt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.ticket.security.token.IssuedAuthTokens;
import com.ticket.security.token.RedisRefreshTokenStore;

@SuppressWarnings("NonAsciiCharacters")
@ExtendWith(MockitoExtension.class)
class JwtAuthTokenIssuerTest {
    @Mock
    private JwtAccessTokenCodec jwtAccessTokenCodec;

    @Mock
    private RedisRefreshTokenStore refreshTokenStore;

    private JwtAuthTokenIssuer jwtAuthTokenIssuer() {
        return new JwtAuthTokenIssuer(
                jwtAccessTokenCodec, new JwtProperties("ticket", "secret", 1800L, 1209600L), refreshTokenStore);
    }

    @Test
    void issue_tokens_returns_access_and_refresh_tokens() {
        when(jwtAccessTokenCodec.createAccessToken(any(), any())).thenReturn("access-token");
        when(refreshTokenStore.createRefreshToken(7L, 1209600L)).thenReturn("refresh-token");

        IssuedAuthTokens result = jwtAuthTokenIssuer().issueTokens(7L, "MEMBER");

        assertThat(result.accessToken()).isEqualTo("access-token");
        assertThat(result.refreshToken()).isEqualTo("refresh-token");
        assertThat(result.expiresIn()).isEqualTo(1800L);
        assertThat(result.memberId()).isEqualTo(7L);
    }
}
