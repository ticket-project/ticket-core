package com.ticket.booking;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 주문 만료 청소가 한 트랜잭션에서 만료시킨 주문들을 알리는 도메인 이벤트다. 묶음 하나(최대 100건)마다 하나 발행한다. 취소는 이 이벤트가 아니라 {@link OrderTerminated}를 발행한다.
 *
 * <p>주문마다 이벤트를 내면 후처리도 주문마다 publication 기록(처리 중·완료)과 주문 재조회를 해서 주문 한 건에 DB 6문장을 쓴다. 묶음으로 내면 그 일이 묶음당 한 번이다
 * (docs/plans/order-expiration-batch.md D4).
 *
 * <p>{@code holdKey}는 담지 않는다. publication의 {@code serialized_event}가 {@code VARCHAR(4000)}이라 100건의 hold key(최대 64자)를
 * 담으면 넘칠 수 있다. listener가 {@code orderIds}로 주문을 다시 읽어 얻는다. Modulith가 이 클래스 이름을 publication에 저장하므로 패키지와 이름을 바꾸지 않는다.
 *
 * @param eventId 이 발행의 고유 식별자
 * @param schemaVersion 이벤트 payload 스키마 버전. 초기값은 1이다
 * @param orderIds 만료시킨 주문 id. id 오름차순이다
 * @param occurredAt 청소가 만료시킨 시각
 */
public record OrdersExpired(UUID eventId, int schemaVersion, List<Long> orderIds, Instant occurredAt) {
    public static final int SCHEMA_VERSION = 1;

    public OrdersExpired {
        orderIds = List.copyOf(orderIds);
    }
}
