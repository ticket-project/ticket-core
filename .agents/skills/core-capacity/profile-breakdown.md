# 요청 안의 단계별 CPU (Datadog 프로파일 API)

요청 하나의 CPU가 단계마다 얼마인지 볼 때 읽는다. 예: 주문 생성 중 회원 확인·좌석 확인·주문 저장 몫. 설계 후보를 비교하거나 개선이
그 단계를 줄였는지 확인할 때 쓴다. 값은 Datadog 프로파일러 화면의 플레임 그래프 검색 `focus_on(...)`과 같다(2026-11-20 주문 생성
8개 단계로 대조).

## 규칙

- **읽는 값은 하나다.** `v2.ProfilingApi.getProfilingFlamegraph`에 요청 필터(`endpointRegexFilter`)와 프레임 필터(`frameRegexFilter`)를
  함께 주고 `totalMatchingValue`(초/분)만 읽는다. 그 프레임과 그 아래에서 쓴 CPU 합계다.
- **스택 목록(`sortedStacktracesWithValues`)으로 단계를 나누지 않는다.** 깊은 스택을 85~113단계쯤에서 합쳐 돌려줘 단계 합이 맞지 않는다.
  호출 그래프(`getProfilingCallGraph`)는 요청 필터를 적용하지 않으니 단계 값에 쓰지 않는다.
- **프레임 필터는 패키지·클래스·메서드를 따로 맞춘다.** 둘을 이은 `PendingOrderCreator\.create`는 0이다.

  | 노리는 것 | 정규식 | 비고 |
  | --- | --- | --- |
  | 클래스 | `^PendingOrderCreator$` | 클래스 이름만 들어 있다 |
  | 메서드 | `^leaseSeats\(` | 메서드 칸에는 `leaseSeats(Hold, List)`처럼 인자가 붙는다. `^create$`는 0 |
  | 패키지 | `com\.ticket\.security\.jwt` | |
  | 여러 개 | `A\|B` | 합집합이다. 겹치는 시간은 한 번만 센다 |

- **흔한 메서드 이름은 다른 클래스까지 잡는다.** `execute`는 주문 생성 안에서 JDBC 등 여러 클래스의 `execute`를 합쳐 1.33초/분이 나왔다.
  기본은 클래스로 고른다. 메서드로 고를 때는 우리 코드에만 있을 이름(`requireActive`, `leaseSeats`)을 쓰고, `rg "requireActive\("
  src/main/java`로 그 이름이 우리 코드 안에서 하나인지 본다. `execute`·`read`·`create`·`save`·`get`처럼 라이브러리에도 흔한 이름은 쓰지
  않는다. 이름 중복은 API로 확인하지 못한다(호출 그래프가 노드 250개까지만 돌려줘 작은 메서드가 빠진다).
- **값의 단위는 결과마다 다르다.** 같은 요청 안에서도 큰 값은 초, 작은 값은 마이크로초로 온다(`Http11InputBuffer` 833 마이크로초/분).
  아래 코드는 단위를 바꾸고, 모르는 단위면 멈춘다. 단위를 빼먹으면 833을 초로 읽어 요청 전체의 375배가 나온다.
- **정규식은 RE2다.** `(?!...)` 같은 앞보기는 400 오류다. 빼고 싶은 것은 고를 것을 나열해 쓴다.
- **라이브러리 패키지 필터는 감싸는 프레임 때문에 부푼다.** 필터·프록시처럼 아래 일을 감싸는 프레임이 있으면 그 아래 전부가 잡힌다.
  주문 생성에서 Micrometer 47%, Redisson·Netty 86%, Hikari 21%가 나왔다. 단계는 우리 클래스로 고르고, 라이브러리 몫은 감싸지 않는
  것(Datadog 추적기 내부 등)만 참고로 본다. Tomcat `WsFilter`가 모든 HTTP 요청을 감싸 WebSocket 패키지 필터도 부푼다(2026-11-20 48%).
- **깊은 스택은 끝이 잘린다.** 130단계쯤 넘는 표본은 깊은 쪽 프레임이 빠지고 끝에 엉뚱한 프레임이 붙는다(2026-11-20: 좌석 임대
  `UPDATE` 스택 끝에 Redisson `CommandDecoder`). 그래서 DB 드라이버·Redis 클라이언트처럼 스택 끝에 오는 라이브러리 몫은 순위 근거로 쓰지
  않는다. 중간 깊이의 우리 클래스·메서드 값은 영향이 없다(함께 나올 수 없는 `leaseSeats`·`requireActive` 교차 0).
- **교차는 합집합으로 낸다.** 두 필터를 함께 거는 옵션은 없다. A와 B가 함께 있는 몫 = A + B − `A|B`.
- **요청 밖·스레드별 몫은 표본 값으로 고른다.** 요청 이름이 없는 표본은 `endpointRegexFilter: "^_UNASSIGNED_$"`, 스레드는
  `attribute: "thread"`와 `attributeValuesRegexFilter`(예: `^(GC Thread|G1 )`, `^C[12] Compiler`, `^redisson`, `^http-nio-8080-exec`)로
  고른다. 표본에 붙은 값이라 스택 깊이와 무관하고 서로 겹치지 않는다. 응답의 `topEndpoints`·`topAttributeValues`는 상위 10개만 준다.
- **`@Transactional`의 시작·커밋은 메서드 밖(프록시)에서 돈다.** `PendingOrderCreator` 값에는 커밋이 없다. `^JpaTransactionManager$`를
  따로 읽어 더한다(주문 생성에서 7.3%).
- **메서드 값은 그 클래스 값을 넘을 수 없다.** 아래 코드는 `parent`를 적은 단계마다 이것을 검사한다. 넘으면 다른 클래스가 섞인 것이다.
- **화면의 "분당 CPU" 절대값은 Core CPU 총량과 맞지 않는다.** 비율만 쓰고, ms는 아래 "환산"처럼 실행 결과의 정확한 값으로 바꾼다.
- **상위 단계가 하위 단계 합보다 작으면 하위 값을 쓴다.** 주문 생성에서 `CreateOrderUseCase` 0.76초/분 < 하위 합 1.22초/분이었다. 깊은
  스택의 위쪽(호출한 쪽)이 표본에서 잘린 것으로 본다(추정). 그래서 상위 합에서 하위 합을 빼 "공통 비용"을 내지 않는다.

## 1. 조건 정하기

- **시간 창**: 같은 코드·같은 조건 실행만 들어가게 잡고, 아래 "환산"에도 **그 창 안의 실행만** 쓴다. 창에 사다리 실행이 섞이면 몫이
  달라진다(11-19 주문 생성 몫: 고정 부하 세 번만 0.1834, 사다리까지 0.1838). 실행 시각은 `summary.json`의
  `client.injectionWindowUtc`다. 다음 실행이 시작되기 전까지로 잡는다.
- **버전**: 버전이 섞이지 않게 `version:<커밋 전체>`를 붙인다(`DD_VERSION`이 커밋이다. `server-conditions.txt`의 image 태그).
- **요청 이름**: `summary.json`의 `coreRequests` 키와 같다(예 `POST /api/v1/orders`). 정규식은 `^...$`로 고정한다. `{}`는 `\{\}`로 쓴다.

## 2. Datadog MCP `execute_code`로 읽기

맨 위 네 상수만 바꾼다.

```js
import { client, v2 } from "@datadog/datadog-api-client";
const WINDOW = ["2026-11-19T03:28:00Z", "2026-11-19T03:34:00Z"];   // UTC
const QUERY = "service:ticket-be env:prod";          // 버전을 고정하려면 " version:<커밋>"을 붙인다
const ENDPOINT = "^POST /api/v1/orders$";
const STEPS = {                                       // 이름: [정규식, 속한 클래스 단계 이름(메서드일 때)]
  "읽기 준비": ["^BookingPreflightReader$"],
  "주문 저장": ["^PendingOrderCreator$"],
  "회원 확인": ["^requireActive\\(", "읽기 준비"],
  "좌석 확인": ["^requireAvailableSeats\\(", "읽기 준비"],
  "좌석 선점": ["^leaseSeats\\(", "주문 저장"],
  "Redis 선점": ["^saveIfAbsent\\("],
  "커밋 뒤 Redis": ["^clearSelectionsAndPublishHeld\\("],
};
const api = new v2.ProfilingApi(client.createConfiguration());
// 단위는 결과마다 다르다(초·밀리초·마이크로초 등). 모르는 단위면 멈춘다.
const sec = v => { const k = { nanoseconds: 1e-9, microseconds: 1e-6, milliseconds: 1e-3, seconds: 1, minutes: 60 }[v.unit];
  if (k === undefined) throw new Error(`모르는 단위: ${v.unit}`); return v.value * k; };
const read = (extra) => api.getProfilingFlamegraph({ body: { profileType: "cpu-time",
  filter: { query: QUERY, from: new Date(WINDOW[0]), to: new Date(WINDOW[1]) },
  limitTopStacktraces: 1, maxStackTraceSize: 1, percentCutoff: 0, ...extra } }).then(r => sec(r.totalMatchingValue));
const all = await read({});
const endpoint = await read({ endpointRegexFilter: ENDPOINT });
const steps = {};
for (const [name, [re]] of Object.entries(STEPS)) {
  const v = await read({ endpointRegexFilter: ENDPOINT, frameRegexFilter: re });
  steps[name] = { perMin: +v.toFixed(3), ofEndpoint: +(v / endpoint).toFixed(4) };
}
const overParent = Object.entries(STEPS).filter(([n, [, p]]) => p && steps[n].perMin > steps[p].perMin).map(([n]) => n);
return { window: WINDOW, query: QUERY, endpoint: ENDPOINT,
  endpointShareOfAll: +(endpoint / all).toFixed(4), endpointPerMin: +endpoint.toFixed(3), steps,
  zeroMatches: Object.entries(steps).filter(([, s]) => s.perMin === 0).map(([n]) => n), overParent };
```

- 위 `STEPS`의 클래스·메서드 이름은 예시 창(11-19, `e239a3e4`) 버전 기준이다. 2026-11-20 뒤 버전(ADR 0024)은
  `BookingPreflightReader`·`saveIfAbsent`가 없고, 좌석 선점은 `^holdSeats\\(`, 커밋 뒤 Redis 표시는 `^markHeld\\(`다. 재는 창의 버전에
  맞춰 고친다. 2026-11-25~ADR 0026 전 버전(ADR 0025)은 Redis 표시가 요청이 아니라 `OrderCreated` 리스너
  (`task-*` 스레드, 요청 이름 없음)에서 돈다. ADR 0026 뒤 버전은 다시 주문 생성 요청 안의 `^markHeld\\(`다.
- `zeroMatches`에 이름이 있으면 정규식이 틀린 것이다. 규칙의 표를 다시 본다.
- `overParent`에 이름이 있으면 그 메서드 값에 다른 클래스가 섞였다. 클래스로 고르거나 더 고유한 이름을 쓴다.
- 결과와 조건(시간 창, 쿼리, 정규식)을 그대로 일지에 붙인다.

## 3. 환산 (요청 하나당 ms)

```
요청 하나의 단계 ms = ofEndpoint × endpointShareOfAll × (사용자당 Core CPU ms) ÷ (사용자당 그 요청 수)
```

- 사용자당 Core CPU ms: 시간 창 안 실행들의 `summary.json` `server.coreCpuMsPerUser` 평균(Core CPU 카운터의 실행 전후 차이라 정확하다).
- 사용자당 그 요청 수: 같은 실행들의 `coreRequests["<요청>"].count` 합 ÷ `users` 합.
- 보기(11-19 A2 300 u/s 세 번, 위 코드의 창): `POST /api/v1/orders` 몫 0.1834, 사용자당 8.07ms, 사용자당 주문 0.897 → 주문 하나
  0.1834 × 8.07 ÷ 0.897 = 1.65ms. 읽기 준비(0.2464) 0.41ms, 주문 저장(0.2536) 0.42ms.

gatling-test 저장소 최상위에서 실행한다. `-Filter`는 시간 창 안 실행 폴더와 맞춘다.

```powershell
$runs = Get-ChildItem distributed-results-join\capacity -Directory -Filter '20261119-12*-fixed-a2-*'   # 시간 창 안 실행
$s = $runs | ForEach-Object { Get-Content (Join-Path $_.FullName summary.json) -Raw | ConvertFrom-Json }
$cpu = ($s | ForEach-Object { $_.server.coreCpuMsPerUser } | Measure-Object -Average).Average
$per = ($s | ForEach-Object { $_.coreRequests.'POST /api/v1/orders'.count } | Measure-Object -Sum).Sum / ($s | ForEach-Object { $_.users } | Measure-Object -Sum).Sum
"사용자당 CPU {0:N2}ms, 사용자당 요청 {1:N3}" -f $cpu, $per
```
