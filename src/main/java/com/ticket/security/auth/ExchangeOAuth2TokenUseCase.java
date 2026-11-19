package com.ticket.security.auth;

import org.springframework.stereotype.Service;

import com.ticket.member.api.MemberAccountApi;
import com.ticket.security.exception.AuthException;
import com.ticket.security.exception.SecurityErrorCode;
import com.ticket.security.jwt.JwtAuthTokenIssuer;
import com.ticket.security.oauth.RedisOAuth2AuthCodeStore;
import com.ticket.security.token.IssuedAuthTokens;
import com.ticket.shared.exception.InvalidRequestException;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class ExchangeOAuth2TokenUseCase {
    private final RedisOAuth2AuthCodeStore oauth2AuthCodeStore;
    private final MemberAccountApi memberAccountApi;
    private final JwtAuthTokenIssuer authTokenIssuer;

    public record Input(String code) {
        public Input {
            if (code == null || code.isBlank()) {
                throw new InvalidRequestException("code는 필수입니다.");
            }
        }
    }

    /** 새 토큰 한 쌍을 돌려준다. refresh token은 쿠키로만 내보내야 하므로 응답 본문 변환은 컨트롤러가 한다. */
    public IssuedAuthTokens execute(final Input input) {
        // 코드가 없거나 만료됐을 때와 회원이 탈퇴했을 때를 구분하지 않는다.
        return oauth2AuthCodeStore
                .consumeCode(input.code())
                .flatMap(memberAccountApi::findActiveIdentity)
                .map(member -> authTokenIssuer.issueTokens(member.memberId(), member.role()))
                .orElseThrow(() -> new AuthException(SecurityErrorCode.E1000, "유효하지 않거나 만료된 인증 코드입니다."));
    }
}
