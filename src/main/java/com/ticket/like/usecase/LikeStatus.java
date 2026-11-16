package com.ticket.like.usecase;

import com.fasterxml.jackson.annotation.JsonProperty;

/** 찜 추가·취소·상태 조회가 함께 돌려주는 현재 상태다. 공개 API JSON 이름 {@code showId}는 대상이 공연뿐이던 시절의 계약이라 그대로 고정한다. */
public record LikeStatus(@JsonProperty("showId") Long targetId, boolean liked, long likeCount) {}
