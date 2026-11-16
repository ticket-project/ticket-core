package com.ticket.security.auth;

import org.springframework.stereotype.Service;

import com.ticket.member.api.AuthenticatedMember;
import com.ticket.member.api.MemberAccountApi;
import com.ticket.security.exception.AuthException;
import com.ticket.security.exception.SecurityErrorCode;
import com.ticket.security.jwt.JwtAuthTokenIssuer;
import com.ticket.security.token.AuthRefreshToken;
import com.ticket.security.token.IssuedAuthTokens;
import com.ticket.security.token.RedisRefreshTokenStore;
import com.ticket.shared.exception.NotFoundException;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class RefreshAuthTokenUseCase {
    private final RedisRefreshTokenStore refreshTokenStore;
    private final MemberAccountApi memberAccountApi;
    private final JwtAuthTokenIssuer authTokenIssuer;

    /** 새 토큰 한 쌍을 돌려준다. refresh token은 쿠키로만 내보내야 하므로 응답 본문 변환은 컨트롤러가 한다. */
    public IssuedAuthTokens execute(final Input input) {
        final Long memberId = refreshTokenStore
                .consume(input.refreshToken())
                .orElseThrow(() -> new AuthException(SecurityErrorCode.E1000, "유효하지 않거나 만료된 리프레시 토큰입니다."));
        final AuthenticatedMember member;
        try {
            member = memberAccountApi.getActiveIdentity(memberId);
        } catch (final NotFoundException exception) {
            throw new AuthException(SecurityErrorCode.E1000, "유효하지 않거나 만료된 리프레시 토큰입니다.");
        }
        return authTokenIssuer.issueTokens(member.memberId(), member.role());
    }

    public record Input(AuthRefreshToken refreshToken) {
        /** API 경계에서 받은 원문을 값 객체로 바꾼다. 컨트롤러가 도메인 타입을 알지 않아도 되고, 형식이 올바르지 않으면 이 지점에서 인증 오류로 걸린다. */
        public static Input from(final String rawRefreshToken) {
            return new Input(AuthRefreshToken.from(rawRefreshToken));
        }
    }
}
