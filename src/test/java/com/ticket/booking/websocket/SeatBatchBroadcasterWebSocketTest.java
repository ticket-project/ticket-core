package com.ticket.booking.websocket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;
import org.apache.tomcat.websocket.server.WsSci;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.messaging.Message;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.broker.AbstractBrokerMessageHandler;
import org.springframework.messaging.simp.broker.SimpleBrokerMessageHandler;
import org.springframework.messaging.simp.stomp.StompDecoder;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ExecutorSubscribableChannel;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.HttpRequestHandler;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.handler.SimpleUrlHandlerMapping;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.config.annotation.WebMvcStompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketTransportRegistration;
import org.springframework.web.socket.handler.AbstractWebSocketHandler;
import org.springframework.web.socket.messaging.SubProtocolWebSocketHandler;

import com.ticket.booking.seat.port.SeatStatusEvent.SeatStatusAction;
import com.ticket.booking.websocket.SeatStatusRelay.SeatStatusBatch;
import com.ticket.booking.websocket.SeatStatusRelay.SeatStatusChange;
import com.ticket.shared.config.CorsProperties;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import tools.jackson.databind.json.JsonMapper;

/**
 * 실제 Tomcat에 운영과 같은 조합(Spring STOMP 처리기 + Simple Broker + {@link SeatBatchBroadcaster} 감싸개 + {@link WebSocketConfig}의
 * {@code /ws})을 올려, STOMP로 묶음 주소를 구독한 순수 WebSocket 클라이언트가 Spring이 보낸 텍스트 프레임(CONNECTED)과 송신기가 보낸 바이너리 프레임을 한 연결에서 함께
 * 받는지 본다.
 */
@SuppressWarnings({"NonAsciiCharacters", "unchecked"})
class SeatBatchBroadcasterWebSocketTest {
    private static final String ORIGIN = "http://localhost:3000";
    private static final String DESTINATION = "/topic/performance/10/seats/batch";

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private final ExecutorSubscribableChannel inbound = new ExecutorSubscribableChannel();
    private final ExecutorSubscribableChannel outbound = new ExecutorSubscribableChannel();
    private final SimpleBrokerMessageHandler broker =
            new SimpleBrokerMessageHandler(inbound, outbound, new ExecutorSubscribableChannel(), List.of("/topic"));
    private final SubProtocolWebSocketHandler subProtocol = new SubProtocolWebSocketHandler(inbound, outbound);
    private SeatBatchBroadcaster broadcaster;
    private ThreadPoolTaskScheduler scheduler;
    private Tomcat tomcat;

    @BeforeEach
    void setUp() throws Exception {
        final ObjectProvider<AbstractBrokerMessageHandler> provider = mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(broker);
        broadcaster = new SeatBatchBroadcaster(provider, jsonMapper, new SimpleMeterRegistry());

        final CorsProperties corsProperties = mock(CorsProperties.class);
        when(corsProperties.allowedOrigins()).thenReturn(List.of(ORIGIN));
        scheduler = new ThreadPoolTaskScheduler();
        scheduler.initialize();
        final WebMvcStompEndpointRegistry registry = new WebMvcStompEndpointRegistry(
                broadcaster.decorate(subProtocol), new WebSocketTransportRegistration(), scheduler);
        new WebSocketConfig(mock(WebSocketAuthInterceptor.class), corsProperties, broadcaster)
                .registerStompEndpoints(registry);
        // registerStompEndpoints가 STOMP 처리기를 붙인다.
        broker.start();
        subProtocol.start();
        final HttpRequestHandler sockJs = (HttpRequestHandler) ((SimpleUrlHandlerMapping) registry.getHandlerMapping())
                .getUrlMap()
                .get("/ws/**");

        tomcat = new Tomcat();
        tomcat.setBaseDir(Files.createTempDirectory("seat-batch").toString());
        tomcat.setPort(0);
        final Context context = tomcat.addContext("", null);
        context.addServletContainerInitializer(new WsSci(), null);
        Tomcat.addServlet(context, "sockjs", new HttpServlet() {
            @Override
            protected void service(final HttpServletRequest request, final HttpServletResponse response)
                    throws IOException {
                request.setAttribute(
                        HandlerMapping.PATH_WITHIN_HANDLER_MAPPING_ATTRIBUTE,
                        request.getRequestURI().substring("/ws/".length()));
                try {
                    sockJs.handleRequest(request, response);
                } catch (final jakarta.servlet.ServletException e) {
                    throw new IOException(e);
                }
            }
        });
        context.addServletMappingDecoded("/ws/*", "sockjs");
        tomcat.getConnector();
        tomcat.start();
    }

    @AfterEach
    void tearDown() throws Exception {
        broadcaster.destroy();
        subProtocol.stop();
        broker.stop();
        if (tomcat != null) {
            tomcat.stop();
            tomcat.destroy();
        }
        scheduler.shutdown();
    }

    @Test
    void 묶음_주소를_구독한_순수_WebSocket_클라이언트는_묶음을_바이너리_STOMP_프레임으로_받는다() throws Exception {
        final BlockingQueue<WebSocketMessage<?>> received = new LinkedBlockingQueue<>();
        final WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
        headers.setOrigin(ORIGIN);
        final WebSocketSession client = new StandardWebSocketClient()
                .execute(
                        new AbstractWebSocketHandler() {
                            @Override
                            protected void handleTextMessage(
                                    final WebSocketSession session, final TextMessage message) {
                                received.add(message);
                            }

                            @Override
                            protected void handleBinaryMessage(
                                    final WebSocketSession session, final BinaryMessage message) {
                                received.add(message);
                            }
                        },
                        headers,
                        URI.create("ws://localhost:" + tomcat.getConnector().getLocalPort() + "/ws/websocket"))
                .get(5, TimeUnit.SECONDS);
        try {
            client.sendMessage(new TextMessage("CONNECT\naccept-version:1.2\nhost:localhost\n\n\u0000"));
            assertThat(((TextMessage) received.poll(5, TimeUnit.SECONDS)).getPayload())
                    .startsWith("CONNECTED");
            client.sendMessage(new TextMessage("SUBSCRIBE\nid:sub-0\ndestination:" + DESTINATION + "\n\n\u0000"));
            await().atMost(Duration.ofSeconds(5)).until(this::subscribed);
            final SeatStatusBatch batch =
                    new SeatStatusBatch(10L, List.of(new SeatStatusChange(1001L, 1L, SeatStatusAction.HELD)));

            broadcaster.send(10L, batch);

            final WebSocketMessage<?> message = received.poll(5, TimeUnit.SECONDS);
            assertThat(message).isInstanceOf(BinaryMessage.class);
            final ByteBuffer payload = ((BinaryMessage) message).getPayload();
            final byte[] frame = new byte[payload.remaining()];
            payload.get(frame);
            final Message<byte[]> decoded =
                    new StompDecoder().decode(ByteBuffer.wrap(frame)).getFirst();
            assertThat(StompHeaderAccessor.wrap(decoded).getSubscriptionId()).isEqualTo("sub-0");
            assertThat(new String(decoded.getPayload(), StandardCharsets.UTF_8))
                    .isEqualTo(jsonMapper.writeValueAsString(batch));
        } finally {
            client.close();
        }
    }

    private boolean subscribed() {
        final SimpMessageHeaderAccessor accessor = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE);
        accessor.setDestination(DESTINATION);
        return !broker.getSubscriptionRegistry()
                .findSubscriptions(MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders()))
                .isEmpty();
    }
}
