package com.ticket.security.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.ticket.member.api.AuthenticatedMember;
import com.ticket.member.api.MemberAccountApi;
import com.ticket.member.exception.MemberNotFoundException;
import com.ticket.security.exception.AuthException;
import com.ticket.security.exception.SecurityErrorCode;
import com.ticket.security.jwt.JwtAuthTokenIssuer;
import com.ticket.security.oauth.RedisOAuth2AuthCodeStore;
import com.ticket.security.token.IssuedAuthTokens;

@ExtendWith(MockitoExtension.class)
@SuppressWarnings("NonAsciiCharacters")
class ExchangeOAuth2TokenUseCaseTest {
    @Mock
    private RedisOAuth2AuthCodeStore oauth2AuthCodeStore;

    @Mock
    private MemberAccountApi memberAccountApi;

    @Mock
    private JwtAuthTokenIssuer authTokenIssuer;

    @InjectMocks
    private ExchangeOAuth2TokenUseCase useCase;

    @Test
    void valid_code_issues_tokens() {
        AuthenticatedMember member = new AuthenticatedMember(1L, "MEMBER");
        IssuedAuthTokens response =
                new IssuedAuthTokens("access-token-value", "refresh-token-value", "Bearer", 1800L, 1209600L, 7L);

        when(oauth2AuthCodeStore.consumeCode("oauth-code")).thenReturn(Optional.of(7L));
        when(memberAccountApi.getActiveIdentity(7L)).thenReturn(member);
        when(authTokenIssuer.issueTokens(1L, "MEMBER")).thenReturn(response);

        assertThat(useCase.execute(new ExchangeOAuth2TokenUseCase.Input("oauth-code")))
                .isSameAs(response);
        verify(oauth2AuthCodeStore).consumeCode("oauth-code");
        verify(memberAccountApi).getActiveIdentity(7L);
        verify(authTokenIssuer).issueTokens(1L, "MEMBER");
    }

    @Test
    void invalid_code_throws_auth_exception() {
        when(oauth2AuthCodeStore.consumeCode("invalid")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.execute(new ExchangeOAuth2TokenUseCase.Input("invalid")))
                .isInstanceOf(AuthException.class)
                .hasFieldOrPropertyWithValue("errorCode", SecurityErrorCode.E1000);
    }

    @Test
    void withdrawn_member_cannot_exchange_code() {
        when(oauth2AuthCodeStore.consumeCode("oauth-code")).thenReturn(Optional.of(7L));
        when(memberAccountApi.getActiveIdentity(7L)).thenThrow(new MemberNotFoundException());

        assertThatThrownBy(() -> useCase.execute(new ExchangeOAuth2TokenUseCase.Input("oauth-code")))
                .isInstanceOf(AuthException.class)
                .hasFieldOrPropertyWithValue("errorCode", SecurityErrorCode.E1000)
                .hasMessage(SecurityErrorCode.E1000.getMessage());
    }
}
