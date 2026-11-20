package com.ticket.security.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.util.MultiValueMap;

import com.ticket.member.api.SocialAccountSnapshot;
import com.ticket.member.api.SocialProvider;

@SuppressWarnings("NonAsciiCharacters")
@ExtendWith(MockitoExtension.class)
class ProviderSocialAccountUnlinkerTest {
    @Mock
    private KakaoUnlinkApiClient kakaoUnlinkApiClient;

    /** 카카오 unlink는 admin key 헤더와 form data({@code target_id_type=user_id}, {@code target_id})로 보낸다. */
    @Test
    @SuppressWarnings("unchecked")
    void 정상요청이면_카카오_unlink_API를_카카오_form_형식으로_호출한다() {
        final ProviderSocialAccountUnlinker unlinker = unlinker("admin-key");

        unlinker.unlink(kakao("123"));

        final ArgumentCaptor<MultiValueMap<String, String>> formCaptor = ArgumentCaptor.forClass(MultiValueMap.class);
        verify(kakaoUnlinkApiClient).unlink(eq("KakaoAK admin-key"), formCaptor.capture());
        assertThat(formCaptor.getValue().getFirst("target_id_type")).isEqualTo("user_id");
        assertThat(formCaptor.getValue().getFirst("target_id")).isEqualTo("123");
    }

    @Test
    void 카카오_API_실패는_던지지_않는다() {
        final ProviderSocialAccountUnlinker unlinker = unlinker("admin-key");
        doThrow(new IllegalStateException("boom")).when(kakaoUnlinkApiClient).unlink(anyString(), any());

        assertThatCode(() -> unlinker.unlink(kakao("123"))).doesNotThrowAnyException();
    }

    @Test
    void 카카오_외_provider는_외부_API를_호출하지_않는다() {
        final ProviderSocialAccountUnlinker unlinker = unlinker("admin-key");

        unlinker.unlink(new SocialAccountSnapshot(SocialProvider.GOOGLE, "google-123"));

        verifyNoInteractions(kakaoUnlinkApiClient);
    }

    private ProviderSocialAccountUnlinker unlinker(final String adminKey) {
        return new ProviderSocialAccountUnlinker(kakaoUnlinkApiClient, adminKey);
    }

    private SocialAccountSnapshot kakao(final String providerId) {
        return new SocialAccountSnapshot(SocialProvider.KAKAO, providerId);
    }
}
