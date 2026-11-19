package com.ticket.booking.seat.endpoint;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.concurrent.Executor;
import java.util.concurrent.ForkJoinPool;
import java.util.zip.GZIPOutputStream;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.LoadingCache;
import com.github.benmanes.caffeine.cache.Ticker;
import com.ticket.booking.seat.usecase.GetShowSeatMapUseCase;
import com.ticket.shared.web.ApiResponse;

import tools.jackson.databind.json.JsonMapper;

/**
 * 공연 좌석 배치도 응답 본문을 JSON 바이트와 gzip 바이트로 만들어 공연별로 재사용한다.
 *
 * <p><b>왜 객체가 아니라 응답 바이트를 담는가.</b> 예매 화면에 들어오는 사용자마다 한 번 부르는 응답(15,000석이면 JSON 2.2MB, gzip 134KB)이다. 조합 결과만 담으면 요청마다
 * JSON 변환(약 13ms)과 응답 gzip(약 15ms, 당시 Tomcat 압축)이 남는다(gatling-test capacity-log 2026-11-05, 운영 호스트에서 Core 직접 호출). 결과는
 * 모든 사용자에게 같고 좌석 상태를 담지 않아 판정과 무관하다.
 *
 * <p><b>10분이 지나면 버리지 않고 뒤에서 새로 만든다.</b> 만든 지 10분이 지난 뒤 첫 요청은 옛 본문을 바로 받고, 새 본문은 다른 스레드가 만든다. 예전처럼 10분 뒤 버리면 다시 만드는 동안
 * 같은 공연을 찾는 요청이 모두 기다려 부하 측정에서 약 11분마다 배치도 p99만 1초를 넘었다(gatling-test capacity-log 2026-11-19 P-054). 등급 이름·가격·좌표가 바뀌면
 * 화면에 10분 남짓 옛 값이 보이는 것은 그대로다. 다시 만들다 실패하면 옛 본문을 계속 주고 다음 요청 때 다시 시도한다. 한 시간 동안 아무도 보지 않은 공연은 버린다. Spring
 * {@code @Cacheable}로는 뒤에서 새로 만들 수 없어(공연 ID만으로 값을 다시 만드는 함수가 필요하다) 이 클래스가 캐시를 직접 가진다.
 *
 * <p><b>캐시를 use case 밖에 둔다.</b> 처음 만드는 동안 같은 공연을 찾는 요청은 기다린다. 읽기 트랜잭션은 use case 안에서만 열리므로 기다리는 요청은 DB connection을 쥐지
 * 않는다.
 */
@Component
public class ShowSeatMapBody {
    static final Duration REFRESH_AFTER = Duration.ofMinutes(10);
    static final Duration EXPIRE_AFTER_ACCESS = Duration.ofHours(1);
    /** 15,000석 배치도 하나가 JSON·gzip 합쳐 약 2.4MB다. 동시에 판매하는 인기 공연 수만큼만 담는다. */
    static final long MAXIMUM_SIZE = 10;

    private final GetShowSeatMapUseCase getShowSeatMapUseCase;
    private final JsonMapper jsonMapper;
    private final LoadingCache<Long, Encoded> bodies;

    @Autowired
    public ShowSeatMapBody(final GetShowSeatMapUseCase getShowSeatMapUseCase, final JsonMapper jsonMapper) {
        this(getShowSeatMapUseCase, jsonMapper, Ticker.systemTicker(), ForkJoinPool.commonPool());
    }

    /** 시계와 새로 만드는 스레드를 바꿔 끼우는 테스트용 생성자다. */
    ShowSeatMapBody(
            final GetShowSeatMapUseCase getShowSeatMapUseCase,
            final JsonMapper jsonMapper,
            final Ticker ticker,
            final Executor executor) {
        this.getShowSeatMapUseCase = getShowSeatMapUseCase;
        this.jsonMapper = jsonMapper;
        this.bodies = Caffeine.newBuilder()
                .refreshAfterWrite(REFRESH_AFTER)
                .expireAfterAccess(EXPIRE_AFTER_ACCESS)
                .maximumSize(MAXIMUM_SIZE)
                .ticker(ticker)
                .executor(executor)
                .build(this::encode);
    }

    /** 같은 본문의 압축 전·후 바이트다. 호출한 쪽은 고치지 않는다. */
    @SuppressWarnings("ArrayRecordComponent")
    public record Encoded(byte[] json, byte[] gzip) {}

    public Encoded read(final long showId) {
        return bodies.get(showId);
    }

    private Encoded encode(final Long showId) {
        final byte[] json = jsonMapper.writeValueAsBytes(
                ApiResponse.success(getShowSeatMapUseCase.execute(new GetShowSeatMapUseCase.Input(showId))));
        return new Encoded(json, gzip(json));
    }

    private static byte[] gzip(final byte[] json) {
        final ByteArrayOutputStream out = new ByteArrayOutputStream(json.length / 8);
        try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
            gzip.write(json);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }
}
