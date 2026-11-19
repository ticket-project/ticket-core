package com.ticket.security.jwt;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** {@code security.jwt.*} 바인딩이다. 값은 application.yml이 정하고, secret-key·만료 시간은 기본값 없는 환경 변수라 없으면 기동이 실패한다. */
@ConfigurationProperties(prefix = "security.jwt")
public record JwtProperties(
        String issuer, String secretKey, long accessTokenExpirationSeconds, long refreshTokenExpirationSeconds) {}
