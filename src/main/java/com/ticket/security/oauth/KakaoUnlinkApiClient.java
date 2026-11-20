package com.ticket.security.oauth;

import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

/** 카카오 사용자 연결 해제({@code POST /v1/user/unlink}) 클라이언트다. base-url·timeout은 {@code spring.http.serviceclient.kakao}. */
@HttpExchange
public interface KakaoUnlinkApiClient {
    @PostExchange(url = "/v1/user/unlink", contentType = "application/x-www-form-urlencoded")
    void unlink(
            @RequestHeader("Authorization") String authorization, @RequestBody MultiValueMap<String, String> formData);
}
