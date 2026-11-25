package com.ticket.booking.websocket;

import java.security.Principal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.stereotype.Component;

import com.ticket.booking.admission.BookingEntryGuard;
import com.ticket.member.api.AuthenticatedMember;
import com.ticket.security.api.AccessTokenAuthenticationApi;
import com.ticket.shared.exception.TicketException;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * STOMP 프레임 인증·인가 인터셉터. 클라이언트가 보내는 프레임을 허용 목록으로 걸러, 목록에 없는 종류는 모두 거부한다.
 *
 * <ul>
 *   <li>연결({@code CONNECT}·{@code STOMP} 명령): {@code Authorization: Bearer} JWT로 회원을 인증해 세션 사용자로 둔다. 실패하면 연결을 차단한다. 명령이
 *       아니라 메시지 종류({@link SimpMessageType#CONNECT})로 판정해야 {@code STOMP} 명령으로 인증을 건너뛰지 못한다.
 *   <li>SUBSCRIBE: 인증된 세션만, 좌석 알림 주소 두 개만 구독할 수 있다.
 *       <ul>
 *         <li>{@code /topic/performance/{performanceId}/seats}: 운영 FE가 입장권 없이 구독하는 옛 주소라 입장권을 검사하지 않는다
 *             (docs/architecture.md "프론트엔드 호환").
 *         <li>{@code /topic/performance/{performanceId}/seats/batch}: {@code X-Admission-Token} 헤더로
 *             {@link BookingEntryGuard}를 통과해야 한다(HTTP 좌석 API와 같은 예매 진입 검사).
 *       </ul>
 *   <li>UNSUBSCRIBE·DISCONNECT·하트비트: 세션 유지와 정리에 필요해 그대로 통과한다.
 *   <li>SEND와 그 밖의 프레임(ACK·NACK·트랜잭션): 서버가 클라이언트 메시지를 받는 기능이 없으므로 거부한다. SEND를 열면 {@code /topic} 주소로 다른 구독자에게 임의 메시지를
 *       퍼뜨릴 수 있다.
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WebSocketAuthInterceptor implements ChannelInterceptor {
    private static final String BEARER_PREFIX = "Bearer ";
    private static final String AUTHORIZATION_HEADER = "Authorization";
    private static final String ADMISSION_TOKEN_HEADER = "X-Admission-Token";
    private static final Pattern SEAT_TOPIC = Pattern.compile("/topic/performance/(\\d+)/seats(/batch)?");

    private final AccessTokenAuthenticationApi accessTokenAuthenticationApi;
    private final BookingEntryGuard bookingEntryGuard;
    private final Clock clock;

    @Override
    public Message<?> preSend(final Message<?> message, final MessageChannel channel) {
        final StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        final SimpMessageType messageType = accessor == null ? null : accessor.getMessageType();
        if (accessor == null || messageType == null) {
            log.warn("STOMP 헤더가 없는 메시지를 차단합니다.");
            throw new MessageDeliveryException("허용하지 않는 메시지입니다");
        }
        switch (messageType) {
            case CONNECT -> authenticate(accessor);
            case SUBSCRIBE -> checkSubscription(accessor);
            case UNSUBSCRIBE, DISCONNECT, HEARTBEAT -> {}
            default -> {
                log.warn("허용하지 않는 STOMP 프레임을 차단합니다. command={}", accessor.getCommand());
                throw new MessageDeliveryException("허용하지 않는 프레임입니다");
            }
        }
        return message;
    }

    private void authenticate(final StompHeaderAccessor accessor) {
        final String authorization = accessor.getFirstNativeHeader(AUTHORIZATION_HEADER);
        if (authorization == null || !authorization.startsWith(BEARER_PREFIX)) {
            log.warn("웹소켓 연결 요청에 Authorization 헤더가 없어 연결을 차단합니다.");
            throw new MessageDeliveryException("인증 정보가 없습니다");
        }
        final String token = authorization.substring(BEARER_PREFIX.length());
        final AuthenticatedMember member;
        try {
            member = accessTokenAuthenticationApi.authenticate(token);
        } catch (final TicketException exception) {
            log.warn("웹소켓 JWT 인증에 실패해 연결을 차단합니다.");
            throw new MessageDeliveryException("JWT 인증 실패");
        }
        accessor.setUser(new UsernamePasswordAuthenticationToken(
                member, null, List.of(new SimpleGrantedAuthority("ROLE_" + member.role()))));
        log.info("웹소켓 인증에 성공했습니다. memberId={}", member.memberId());
    }

    private void checkSubscription(final StompHeaderAccessor accessor) {
        final String destination = accessor.getDestination();
        final AuthenticatedMember member = authenticatedMember(accessor.getUser());
        if (member == null) {
            log.warn("인증되지 않은 세션의 구독을 차단합니다. destination={}", destination);
            throw new MessageDeliveryException("인증 정보가 없습니다");
        }
        final Matcher matcher = SEAT_TOPIC.matcher(destination == null ? "" : destination);
        if (!matcher.matches()) {
            log.warn("허용하지 않는 주소의 구독을 차단합니다. destination={}, memberId={}", destination, member.memberId());
            throw new MessageDeliveryException("허용하지 않는 구독 주소입니다");
        }
        if (matcher.group(2) == null) {
            return;
        }
        final Long performanceId = Long.valueOf(matcher.group(1));
        try {
            bookingEntryGuard.check(
                    performanceId,
                    member.memberId(),
                    accessor.getFirstNativeHeader(ADMISSION_TOKEN_HEADER),
                    LocalDateTime.now(clock));
        } catch (final TicketException exception) {
            log.warn("예매 진입 검사에 실패해 좌석 묶음 구독을 차단합니다. performanceId={}, memberId={}", performanceId, member.memberId());
            throw new MessageDeliveryException("예매 진입 검사 실패");
        }
    }

    private static @Nullable AuthenticatedMember authenticatedMember(final @Nullable Principal user) {
        if (user instanceof UsernamePasswordAuthenticationToken authentication
                && authentication.getPrincipal() instanceof AuthenticatedMember member) {
            return member;
        }
        return null;
    }
}
