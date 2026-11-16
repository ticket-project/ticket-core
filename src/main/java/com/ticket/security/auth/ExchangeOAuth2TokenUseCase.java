package com.ticket.security.auth;

import org.springframework.stereotype.Service;

import com.ticket.member.api.AuthenticatedMember;
import com.ticket.member.api.MemberAccountApi;
import com.ticket.security.exception.AuthException;
import com.ticket.security.exception.SecurityErrorCode;
import com.ticket.security.jwt.JwtAuthTokenIssuer;
import com.ticket.security.oauth.RedisOAuth2AuthCodeStore;
import com.ticket.security.token.IssuedAuthTokens;
import com.ticket.shared.exception.InvalidRequestException;
import com.ticket.shared.exception.NotFoundException;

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
        final Long memberId = oauth2AuthCodeStore
                .consumeCode(input.code())
                .orElseThrow(() -> new AuthException(SecurityErrorCode.E1000, "유효하지 않거나 만료된 인증 코드입니다."));
        final AuthenticatedMember member;
        try {
            member = memberAccountApi.getActiveIdentity(memberId);
        } catch (final NotFoundException exception) {
            throw new AuthException(SecurityErrorCode.E1000, "유효하지 않거나 만료된 인증 코드입니다.");
        }
        return authTokenIssuer.issueTokens(member.memberId(), member.role());
    }
}
