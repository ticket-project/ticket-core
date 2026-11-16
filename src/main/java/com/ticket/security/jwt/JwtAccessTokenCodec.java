package com.ticket.security.jwt;

import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.time.Clock;
import java.time.Instant;
import java.util.Date;
import java.util.Objects;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.ticket.member.api.AuthenticatedMember;
import com.ticket.security.api.AccessTokenAuthenticationApi;
import com.ticket.security.exception.AuthException;
import com.ticket.security.exception.SecurityErrorCode;

/**
 * access token을 Nimbus JOSE로 서명·검증한다.
 *
 * <p>jjwt에서 옮기면서 동작을 그대로 맞췄다. 서명 알고리즘은 secret 길이로 정한다(32바이트 이상 HS256, 48 이상 HS384, 64 이상 HS512 — jjwt
 * {@code Keys.hmacShaKeyFor}와 같다). 검증은 이 secret 길이가 허용하는 HS 알고리즘만 받는다. 만료는 주입된 {@link Clock} 기준 허용 오차 0이고, {@code exp}와
 * 같은 순간까지는 유효하다. 만료 판정이 issuer 확인보다 먼저다.
 *
 * <p>실패는 {@link AuthException}(E1000)이고 {@code error.data}에 만료·무효를 가르는 안내 문구를 싣는다. HTTP 필터는 이 문구를 401 응답에 그대로 옮기고,
 * WebSocket CONNECT({@link AccessTokenAuthenticationApi})는 구분 없이 인증 실패로만 본다.
 *
 * <p><b>토큰의 서명·만료만 본다. 회원 DB를 조회하지 않는다.</b> 탈퇴한 회원의 토큰도 만료 전까지는 통과한다 — 탈퇴 회원이 막혀야 하는 곳은 좌석을 실제로 점유하는 주문 생성(booking)과 토큰
 * 재발급·로그인이고, 그곳들이 직접 활성 회원을 확인한다.
 */
@Component
public class JwtAccessTokenCodec implements AccessTokenAuthenticationApi {
    /** 401 {@code error.data} 문구다. FE가 보는 외부 계약이라 바꾸지 않는다. */
    public static final String EXPIRED_MESSAGE = "토큰이 만료되었습니다. 다시 로그인해주세요.";

    public static final String INVALID_MESSAGE = "유효하지 않은 토큰입니다.";

    private static final String ROLE_CLAIM = "role";
    private final JwtProperties jwtProperties;
    private final Clock clock;
    private final JWSAlgorithm signingAlgorithm;
    private final Set<JWSAlgorithm> acceptedAlgorithms;
    private final MACSigner signer;
    private final MACVerifier verifier;

    public JwtAccessTokenCodec(final JwtProperties jwtProperties, final Clock clock) {
        this.jwtProperties = Objects.requireNonNull(jwtProperties, "jwtProperties must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        final byte[] secret = jwtProperties.getSecretKey().getBytes(StandardCharsets.UTF_8);
        this.acceptedAlgorithms = MACSigner.getCompatibleAlgorithms(secret.length * 8);
        this.signingAlgorithm = strongest(acceptedAlgorithms);
        try {
            // 32바이트(256bit) 미만이면 KeyLengthException으로 기동을 막는다.
            this.signer = new MACSigner(secret);
            this.verifier = new MACVerifier(secret);
        } catch (final JOSEException exception) {
            throw new IllegalArgumentException("security.jwt.secret-key must be at least 32 bytes", exception);
        }
    }

    public String createAccessToken(final Long memberId, final String role) {
        Instant issuedAt = clock.instant();
        Instant expiresAt = issuedAt.plusSeconds(jwtProperties.getAccessTokenExpirationSeconds());

        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(jwtProperties.getIssuer())
                .subject(String.valueOf(memberId))
                .claim(ROLE_CLAIM, role)
                .issueTime(Date.from(issuedAt))
                .expirationTime(Date.from(expiresAt))
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader(signingAlgorithm), claims);
        try {
            jwt.sign(signer);
        } catch (final JOSEException exception) {
            throw new IllegalStateException("access token signing failed", exception);
        }
        return jwt.serialize();
    }

    /** 라이브러리 예외는 모두 무효 토큰으로 바꾼다. 라이브러리 예외 타입이 이 모듈 밖으로 나가지 않게 한다. */
    @Override
    public AuthenticatedMember authenticate(final String accessToken) {
        try {
            SignedJWT jwt = SignedJWT.parse(accessToken);
            if (!acceptedAlgorithms.contains(jwt.getHeader().getAlgorithm()) || !jwt.verify(verifier)) {
                throw invalid();
            }
            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            // Nimbus는 숫자 sub를 문자열로 바꿔 읽지만 jjwt는 claim 해석 단계에서 거부했다. 원문 타입으로 같은 시점에 거부한다.
            Object rawSubject = jwt.getPayload().toJSONObject().get("sub");
            if (rawSubject != null && !(rawSubject instanceof String)) {
                throw invalid();
            }
            Date now = Date.from(clock.instant());
            if (claims.getExpirationTime() != null && now.after(claims.getExpirationTime())) {
                throw new AuthException(SecurityErrorCode.E1000, EXPIRED_MESSAGE);
            }
            return toMember(claims, now);
        } catch (final ParseException | JOSEException | IllegalArgumentException exception) {
            throw invalid();
        }
    }

    private static AuthException invalid() {
        return new AuthException(SecurityErrorCode.E1000, INVALID_MESSAGE);
    }

    private AuthenticatedMember toMember(final JWTClaimsSet claims, final Date now) throws ParseException {
        if (claims.getNotBeforeTime() != null && now.before(claims.getNotBeforeTime())) {
            throw new IllegalArgumentException("JWT is not yet valid");
        }
        if (!jwtProperties.getIssuer().equals(claims.getIssuer())) {
            throw new IllegalArgumentException("JWT issuer mismatch");
        }
        String subject = claims.getSubject();
        String role = claims.getStringClaim(ROLE_CLAIM);
        if (subject == null
                || subject.isBlank()
                || role == null
                || role.isBlank()
                || claims.getExpirationTime() == null) {
            throw new IllegalArgumentException("JWT required claim is missing");
        }

        return new AuthenticatedMember(Long.parseLong(subject), role);
    }

    private static JWSAlgorithm strongest(final Set<JWSAlgorithm> algorithms) {
        if (algorithms.contains(JWSAlgorithm.HS512)) {
            return JWSAlgorithm.HS512;
        }
        return algorithms.contains(JWSAlgorithm.HS384) ? JWSAlgorithm.HS384 : JWSAlgorithm.HS256;
    }
}
