package com.ticket.security.auth;

import org.springframework.stereotype.Service;

import com.ticket.member.api.MemberAccountApi;
import com.ticket.security.exception.AuthException;
import com.ticket.security.exception.SecurityErrorCode;
import com.ticket.security.jwt.JwtAuthTokenIssuer;
import com.ticket.security.token.AuthRefreshToken;
import com.ticket.security.token.IssuedAuthTokens;
import com.ticket.security.token.RedisRefreshTokenStore;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class RefreshAuthTokenUseCase {
    private final RedisRefreshTokenStore refreshTokenStore;
    private final MemberAccountApi memberAccountApi;
    private final JwtAuthTokenIssuer authTokenIssuer;

    /** 새 토큰 한 쌍을 돌려준다. refresh token은 쿠키로만 내보내야 하므로 응답 본문 변환은 컨트롤러가 한다. */
    public IssuedAuthTokens execute(final Input input) {
        // 토큰이 없거나 만료됐을 때와 회원이 탈퇴했을 때를 구분하지 않는다.
        return refreshTokenStore
                .consume(input.refreshToken())
                .flatMap(memberAccountApi::findActiveIdentity)
                .map(member -> authTokenIssuer.issueTokens(member.memberId(), member.role()))
                .orElseThrow(() -> new AuthException(SecurityErrorCode.E1000, "유효하지 않거나 만료된 리프레시 토큰입니다."));
    }

    public record Input(AuthRefreshToken refreshToken) {
        /** API 경계에서 받은 원문을 값 객체로 바꾼다. 컨트롤러가 도메인 타입을 알지 않아도 되고, 형식이 올바르지 않으면 이 지점에서 인증 오류로 걸린다. */
        public static Input from(final String rawRefreshToken) {
            return new Input(new AuthRefreshToken(rawRefreshToken));
        }
    }
}
