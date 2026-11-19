package com.ticket.security.token;

/** 발급된 인증 토큰 한 쌍이다. 두 토큰의 만료를 모두 담아, 토큰을 발급한 쪽이 정한 값을 그대로 쓰게 한다. 리프레시 쿠키의 max-age가 저장소 TTL과 어긋나지 않도록 하기 위함이다. */
public record IssuedAuthTokens(
        String accessToken, String refreshToken, long expiresIn, long refreshTokenExpiresIn, Long memberId) {
    /** 로그에 토큰 원문이 남지 않게 가린다. */
    @Override
    public String toString() {
        return "IssuedAuthTokens[accessToken=[REDACTED], refreshToken=[REDACTED], expiresIn=" + expiresIn
                + ", refreshTokenExpiresIn=" + refreshTokenExpiresIn + ", memberId=" + memberId + ']';
    }
}
