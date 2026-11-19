package com.ticket.security.oauth;

import java.util.Map;

import org.jspecify.annotations.Nullable;

import com.ticket.member.api.SocialIdentity;
import com.ticket.member.api.SocialProvider;
import com.ticket.shared.exception.InvalidRequestException;

public final class OAuth2UserInfoMapper {
    private OAuth2UserInfoMapper() {}

    public static SocialIdentity map(final String registrationId, final Map<String, Object> attributes) {
        // registrationId는 application.yml의 spring.security.oauth2.client.registration 키(소문자)다.
        return switch (registrationId) {
            case "google" -> mapGoogle(attributes);
            case "kakao" -> mapKakao(attributes);
            default -> throw new InvalidRequestException("Unsupported social provider: " + registrationId);
        };
    }

    private static SocialIdentity mapGoogle(final Map<String, Object> attributes) {
        return new SocialIdentity(
                SocialProvider.GOOGLE,
                String.valueOf(attributes.get("sub")),
                (String) attributes.get("email"),
                Boolean.TRUE.equals(attributes.get("email_verified")),
                (String) attributes.get("name"));
    }

    private static SocialIdentity mapKakao(final Map<String, Object> attributes) {
        final Map<String, Object> account = getMap(attributes, "kakao_account");
        final Map<String, Object> profile = account == null ? null : getMap(account, "profile");
        final boolean isEmailVerified = account != null
                && Boolean.TRUE.equals(account.get("is_email_valid"))
                && Boolean.TRUE.equals(account.get("is_email_verified"));

        return new SocialIdentity(
                SocialProvider.KAKAO,
                String.valueOf(attributes.get("id")),
                account == null ? null : (String) account.get("email"),
                isEmailVerified,
                profile == null ? null : (String) profile.get("nickname"));
    }

    @SuppressWarnings("unchecked")
    private static @Nullable Map<String, Object> getMap(final Map<String, Object> source, final String key) {
        final Object value = source.get(key);
        if (value instanceof Map<?, ?> mapValue) {
            return (Map<String, Object>) mapValue;
        }
        return null;
    }
}
