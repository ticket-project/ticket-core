# 좌석 묶음 알림을 한 번 만들어 보내기(R1, 설계)

상태: 구현(2026-11-19, `SeatBatchBroadcaster`). "결정할 것" D1~D3은 사용자가 모두 추천안으로 정했다(2026-11-19). 운영 측정 결과는 gatling-test 일지에 남긴다.
2026-11-06 결정 "한 번만 만들기는 안 함"(이유는 기록에 없다)을 다시 여는 설계다.

## 쉬운 말 요약

- 좌석 묶음 알림(`/topic/performance/{performanceId}/seats/batch`)은 0.25초마다 회차당 한 통이다. 바꾸기 전에는 Core가 이 한 통을 구독자마다
  처음부터 다시 만들어 보낸다. 구독자가 1,000명이면 1초에 4,000번 만든다.
- 다시 만드는 이유는 둘이다. ① STOMP 머리말(구독 번호·메시지 번호)이 구독자마다 달라 Spring 브로커가 구독자마다 새 메시지를 만든다.
  ② 텍스트 프레임은 Tomcat이 보낼 때마다 문자열을 UTF-8로 다시 바꾼다. 표준 WebSocket API에 "이미 UTF-8인 바이트를 텍스트로 보내기"가 없다.
- 바꾼 뒤: 묶음 알림만 Spring 브로커를 거치지 않는다. Core가 최종 STOMP 프레임 바이트를 한 번 만들고, 구독자 세션마다 그 바이트를
  **바이너리 프레임**으로 그대로 쓴다. 구독자 수만큼 남는 일은 소켓 쓰기뿐이다.
- 구독 방법, 입장권 검사, 주소, JSON 본문, `content-type: application/json`은 그대로다. 바뀌는 것은 WebSocket 프레임 종류(텍스트 → 바이너리)와
  `message-id` 값의 모양이다. 운영 FE는 옛 주소를 쓰므로 영향이 없다.
- 기대 효과(추정): WebSocket 송신 CPU 18% → 약 5%, 사용자당 CPU 약 10~13% 감소, 같은 CPU로 받는 사용자 약 1.1~1.15배.

## 근거

2026-11-18 15:51~15:58 운영 ECS Core 2대, 03-3 250 u/s 세 번, Datadog 프로파일러 켬. 전체 CPU 대비 포함 시간이다
(gatling-test 일지 2026-11-18 오후 P-042, 같은 구간 호출 그래프를 2026-11-19에 다시 조회).

| 어디 | 비율 | 무엇 |
| --- | --- | --- |
| `StompSubProtocolHandler.handleMessageToClient` | 17.0% | 구독자 한 명에게 보내는 일 전체 |
| ㄴ `WsRemoteEndpointBasic.sendText` | 14.3% | Tomcat 텍스트 전송 |
| ㄴㄴ `Utf8Encoder.encodeLoop`(`encodeNotHasArray`) | 7.8~9.5% | 문자열 → UTF-8, 한 글자씩 |
| ㄴㄴ `WsRemoteEndpointImplBase.writeMessagePart` | 2.8% | 프레임 만들고 소켓에 쓰기 |
| ㄴㄴ Datadog `DDSpan` 시작·끝 | 1.3% | WebSocket 송신마다 span |
| ㄴ `StompEncoder.encode` | 0.8% | 구독자마다 STOMP 프레임 바이트 |
| `SimpleBrokerMessageHandler.handleMessageInternal` | 1.9% | 그중 구독 목록 복사(`LinkedMultiValueMap.clone`) 1.2%는 구독·해제 때 |

코드로 확인한 것(Spring 7.0.9, Tomcat 11.0.24):

- `SimpleBrokerMessageHandler.sendMessageToSubscribers`(391~406행)가 구독마다 `subscription` 머리말을 넣은 새 메시지를 만든다.
- `StompHeaderAccessor`(223행)가 `message-id`를 `세션ID-전역번호`로 매긴다. 그래서 같은 알림도 구독자마다 프레임 바이트가 다르다.
- `StompSubProtocolHandler`(521~527행)는 `content-type`이 `application/octet-stream`일 때만 바이너리로 보내고, 그 밖에는
  `new TextMessage(bytes)`로 보낸다. `TextMessage(byte[])`는 생성자에서 바로 문자열로 푼다(`TextMessage.java` 49행).
- Tomcat `WsRemoteEndpointImplBase.sendString`(252행)은 `CharBuffer.wrap(text)`를 인코더에 넘긴다(328행). 바이트를 그대로 보내는
  `sendMessageBlock(opCode, ByteBuffer)`(340행)는 패키지 안 함수라 쓸 수 없다. `sendBytes`(168~173행)는 인코딩 없이 바이너리 프레임을 보낸다.

## 지금 흐름

1. `SeatStatusRelay.flush`가 회차마다 `SeatStatusBatch`를 `SimpMessagingTemplate.convertAndSend`로 넘긴다.
2. Jackson 변환기가 JSON 바이트를 한 번 만든다.
3. Simple Broker가 구독마다 메시지를 하나씩 만들어 송신 채널(`clientOutboundChannel`, 스레드 풀)에 넣는다.
4. 구독마다: STOMP 프레임 바이트 → 문자열 → Tomcat이 UTF-8로 다시 → 텍스트 프레임 → 소켓.

## 바꾼 뒤 흐름

1. `flush`가 회차마다 JSON 본문을 한 번 만든다(지금과 같다).
2. Simple Broker의 구독 목록에서 이 주소의 구독(세션 ID → 구독 번호)을 읽는다.
3. 구독 번호가 같은 구독끼리 묶어, 묶음마다 STOMP `MESSAGE` 프레임 바이트를 Spring `StompEncoder`로 한 번 만든다.
   측정 시나리오는 모두 `seats-0`, 브라우저 STOMP 라이브러리도 첫 구독이 대개 `sub-0`이라 묶음은 몇 개뿐이다.
4. 구독 세션마다 그 바이트를 `BinaryMessage`로 쓴다. `BinaryMessage(byte[])`는 같은 배열을 감싸기만 하므로 복사가 없다
   (서버 → 클라이언트 프레임은 마스킹하지 않아 Tomcat이 배열을 바꾸지 않는다).

프레임 모양(지금 Spring이 만드는 것과 같고 `message-id` 값만 다르다):

```text
MESSAGE
destination:/topic/performance/{performanceId}/seats/batch
content-type:application/json
subscription:{구독 번호}
message-id:{인스턴스}-{회차}-{묶음 번호}
content-length:{본문 바이트 수}

{"performanceId":...,"changes":[...]}\0
```

## 계약

| 항목 | 지금 | 바꾼 뒤 |
| --- | --- | --- |
| 주소, 구독 방법, 입장권 검사(`WebSocketAuthInterceptor`) | - | 같다 |
| 본문 JSON, `content-type` | `application/json` | 같다 |
| WebSocket 프레임 종류 | 텍스트 | 바이너리(SockJS 세션은 D3) |
| `message-id` | `세션ID-번호`, 구독자마다 다름 | `인스턴스-회차-묶음번호`, 같은 묶음은 모두 같음. STOMP 1.2는 메시지마다 고유하기만 요구한다 |
| 옛 주소 `/topic/performance/{performanceId}/seats`(운영 FE) | - | 같다(지금처럼 `convertAndSend`) |

- 소비자: 측정 시나리오(gatling-test 03-3)는 알림 본문을 읽지 않아 고칠 것이 없다. 운영 FE는 이 주소를 쓰지 않는다. FE가 나중에 옮길 때
  STOMP 라이브러리가 바이너리 프레임의 본문을 글자로 풀어 주는지 확인한다(미확인).
- 롤링 배포 중에는 옛 Core에 붙은 클라이언트는 텍스트, 새 Core에 붙은 클라이언트는 바이너리를 받는다. 본문이 같아 둘 다 받는 클라이언트면 된다.
- 바꾸면 [예매 수명주기](../core-booking-lifecycle.md)의 "알림은 두 주소로 보낸다"에 프레임 종류와 `message-id`를 적는다.

## 설계

### 세션 붙잡기

Spring은 세션 표를 밖에 내주지 않는다. `WebSocketTransportRegistration.addDecoratorFactory`로 Spring 처리기 앞에 감싸개를 둔다.

- 연결되면 세션을 `ConcurrentWebSocketSessionDecorator`(지금 Spring 기본값과 같은 보내기 한도 10초·버퍼 512KB)로 감싸 "세션 ID → 감싼 세션" 표에
  넣고, 감싼 세션을 Spring 처리기에 넘긴다. Spring이 그 위를 한 번 더 감싸도 Spring의 쓰기와 우리 쓰기가 모두 우리 감싸개를 지나 한 줄로 선다.
  같은 세션에 두 스레드가 동시에 쓰면 Tomcat이 예외를 내므로 이 감싸기가 필요하다.
- 감싸개는 다른 스레드가 쓰는 중이면 메시지를 버퍼에 넣고 바로 돌아온다. 한도를 넘으면 세션을 닫는다(지금과 같은 느린 클라이언트 처리).
- 끊기면 표에서 지운다.

### 구독자 찾기 (D2)

Simple Broker 구독 목록(`SimpleBrokerMessageHandler.getSubscriptionRegistry().findSubscriptions`)을 읽는다. 구독·해제·끊김 정리는 Spring이
지금처럼 한다. 이 주소로는 아무도 `convertAndSend`하지 않으므로 Simple Broker가 같은 알림을 또 보내는 일은 없다.

### 보내기 스레드 (D1)

세션을 세션 ID 해시로 K개 묶음으로 나누고 묶음마다 전용 스레드 하나를 둔다. `flush`는 프레임을 만든 뒤 묶음마다 "이 바이트를 내 세션들에 쓴다"
작업을 하나씩 넘긴다.

- 같은 세션은 늘 같은 스레드가 차례로 쓰므로 묶음 알림 순서가 지켜진다(변경분 알림이라 순서가 바뀌면 화면이 옛 상태로 돌아갈 수 있다).
- 느린 클라이언트 하나가 막아도 자기 묶음만 늦어진다.

### 지표

Spring 송신 풀을 지나지 않으므로 `executor_completed_tasks_total{name="clientOutboundChannelExecutor"}`로는 묶음 송신이 더 보이지 않는다.
Micrometer 카운터 두 개를 둔다: 만든 프레임 수, 세션에 쓴 수. 측정에서 "사용자당 WebSocket 송신 수"를 이것으로 본다.

### 그 밖

- 옛 주소는 그대로 `convertAndSend`.
- 멈출 때는 지금처럼 남은 묶음을 한 번 보내고, 보내기 스레드가 끝나기를 기다린다.
- 코드 위치: booking `websocket` 패키지 안. 공개 API·모듈 경계는 바뀌지 않는다.

## 결정할 것

| 번호 | 무엇 | 안 | 추천 |
| --- | --- | --- | --- |
| D1 | 보내기 스레드 | (a) `flush` 스레드 하나가 모두에게 차례로: 가장 단순, 느린 클라이언트 하나가 전원을 최대 Tomcat 쓰기 대기 시간만큼 늦춤 (b) 세션 묶음 K개마다 전용 스레드: 순서 보장, 느린 클라이언트 영향이 1/K (c) Spring 송신 풀에 세션마다 작업 + 세션별 순서 장치: Spring과 가장 비슷하지만 순서 장치를 새로 만들어야 함 | (b), K=4(지금 송신 풀 크기 = 2 vCPU × 2) |
| D2 | 구독자 목록 출처 | (a) Simple Broker 목록 읽기 (b) 구독·해제·끊김을 직접 관리하고 Simple Broker에는 넘기지 않음: 구독 목록 복사 1.2%도 사라지지만 끊김 정리를 새로 만들어야 함 | (a) |
| D3 | SockJS 세션이 묶음 주소를 구독하면 | (a) 텍스트로 보냄(묶음마다 문자열 하나를 만들어 공유, SockJS는 바이너리를 못 보냄) (b) 묶음 주소 구독을 거절 | (a) |

## 효과(추정)

| 안 | 사라지는 것 | 전체 CPU에서 줄어드는 몫 |
| --- | --- | --- |
| 표시만 바꾸기(`octet-stream`, 고르지 않음) | 문자열 왕복 | 약 8~10%p |
| 이 설계 | 문자열 왕복 + 구독자마다 메시지·프레임 만들기·복사 | 약 10~13%p, 할당이 줄어 GC도 감소 |

남는 것: 구독자마다 소켓 쓰기(2.8%), Datadog의 WebSocket 송신 span(1.3%, 이 경로에도 생기는지 미확인). 사용자당 CPU를 X% 줄이면
같은 CPU로 받는 사용자는 1 ÷ (1 − X)배다([사용자당 Core CPU 줄이기](core-cpu-per-user.md) 3차 후보).

## 검증

- 단위: 만든 프레임을 Spring `StompDecoder`로 되읽어 명령·머리말·본문이 맞는지, 구독 번호별로 프레임이 하나씩만 만들어지는지.
- 통합(`SeatStatusRelayIntegrationTest` 확장): 순수 WebSocket STOMP 클라이언트가 바이너리 프레임으로 같은 JSON을 받는지, 연속 묶음의 순서,
  SockJS 클라이언트는 텍스트로 받는지, 끊긴 세션이 표에서 지워지는지.
- `architectureTest`와 booking 모듈 테스트.
- 운영 측정: 기준선은 2026-11-19 오전(`ticket-be:7`, 프로파일러 켬, 마지막 PASS 310 u/s, 사용자당 CPU 290·310에서 11.39·11.22ms).
  배포 뒤 같은 조건(프로파일러 켬)으로 300 u/s 세 번 + 최대 수용량 사다리, 이어서 같은 서버에서 측정 시나리오의 구독 끊기(A2)를 켜고
  300 u/s 세 번 + 사다리. 프로파일에서 `Utf8Encoder`·`StompEncoder`가 사라졌는지 본다.

## 하지 않는 것

- 좌석 알림 전용 WebSocket 주소(R2): 입장권 검사·재연결·생존 확인을 새로 만들어야 하고 클라이언트도 바꿔야 한다.
- 본문을 짧은 이진 형식으로 바꾸기: 소켓 쓰기와 전송량까지 줄지만 계약을 새로 정해야 한다. 이 설계 뒤 다음 단계 후보다.
- 옛 주소 바꾸기: 운영 FE가 쓴다.
