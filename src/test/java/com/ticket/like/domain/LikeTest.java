package com.ticket.like.domain;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

@SuppressWarnings("NonAsciiCharacters")
class LikeTest {
    @Test
    void 회원_id가_없으면_예외를_던진다() {
        // when
        // then
        assertThatThrownBy(() -> new Like(null, LikeType.SHOW, 2L))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("memberId");
    }

    @Test
    void 찜_대상_종류가_없으면_예외를_던진다() {
        // when
        // then
        assertThatThrownBy(() -> new Like(1L, null, 2L))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("likeType");
    }

    @Test
    void 대상_id가_없으면_예외를_던진다() {
        // when
        // then
        assertThatThrownBy(() -> new Like(1L, LikeType.SHOW, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("targetId");
    }
}
