package com.ticket.show.exception;

import com.ticket.shared.exception.ErrorCode;

/**
 * show module이 소유하는 오류 코드다.
 *
 * <p>코드 값은 외부 계약이라 재번호하지 않는다. 같은 E7xxx 대역의 E7001은 {@code LikeErrorCode}가 갖는다.
 */
public enum ShowErrorCode implements ErrorCode {
    E7002("지원하지 않는 정렬 조건입니다.");
    private final String message;

    ShowErrorCode(final String message) {
        this.message = message;
    }

    /** 응답 {@code error.message}로 나가는 공개 문구다. 외부 계약이라 바꾸지 않는다. */
    public String getMessage() {
        return message;
    }
}
