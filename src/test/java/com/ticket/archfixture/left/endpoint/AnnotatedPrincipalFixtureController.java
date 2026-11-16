package com.ticket.archfixture.left.endpoint;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.RestController;

import com.ticket.member.api.AuthenticatedMember;

/** 허용 사례: 인증 주체를 SecurityContext에서만 받는다. */
@RestController
public class AnnotatedPrincipalFixtureController {
    public Long me(@AuthenticationPrincipal final AuthenticatedMember member) {
        return member.memberId();
    }
}
