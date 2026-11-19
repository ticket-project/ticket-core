package com.ticket.security.oauth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

@SuppressWarnings("NonAsciiCharacters")
class OAuth2FrontendRedirectResolverTest {
    private final OAuth2FrontendRedirectResolver resolver =
            new OAuth2FrontendRedirectResolver("http://localhost:3000", "https://oneticket.site");

    @Test
    void 로컬_프론트_origin이면_로컬_프론트_base_url을_고른다() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Origin", "http://localhost:3000");

        assertThat(resolver.resolveFrontendBaseUrl(request)).isEqualTo("http://localhost:3000");
    }

    @Test
    void 운영_도메인_referer면_운영_프론트_base_url을_고른다() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Referer", "https://oneticket.site/login");

        assertThat(resolver.resolveFrontendBaseUrl(request)).isEqualTo("https://oneticket.site");
    }

    @Test
    void origin과_referer가_없으면_프론트_base_url을_고르지_않는다() {
        assertThat(resolver.resolveFrontendBaseUrl(new MockHttpServletRequest()))
                .isNull();
    }

    @Test
    void 저장된_프론트_base_url이_있으면_그_base_url의_콜백으로_보낸다() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setServerName("api.oneticket.site");
        resolver.rememberFrontendBaseUrl(request, "http://localhost:3000");

        assertThat(resolver.resolveRedirectUri(request)).isEqualTo("http://localhost:3000/auth/callback");
    }

    @Test
    void 저장된_프론트_base_url이_없고_운영_주소로_불렸으면_운영_콜백으로_보낸다() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setServerName("api.oneticket.site");

        assertThat(resolver.resolveRedirectUri(request)).isEqualTo("https://oneticket.site/auth/callback");
    }

    @Test
    void 저장된_프론트_base_url이_없고_localhost로_불렸으면_로컬_콜백으로_보낸다() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setServerName("localhost");

        assertThat(resolver.resolveRedirectUri(request)).isEqualTo("http://localhost:3000/auth/callback");
    }
}
