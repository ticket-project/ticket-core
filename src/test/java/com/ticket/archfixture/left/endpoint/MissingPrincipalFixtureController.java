package com.ticket.archfixture.left.endpoint;

import org.springframework.web.bind.annotation.RestController;

import com.ticket.member.api.AuthenticatedMember;

/** 위반 사례: 어노테이션이 없으면 MVC가 이 record를 쿼리 파라미터로 채운다. */
@RestController
public class MissingPrincipalFixtureController {
    public Long me(final AuthenticatedMember member) {
        return member.memberId();
    }
}
