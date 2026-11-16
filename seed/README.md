# seed — 초기 데이터 적재

애플리케이션 밖에서 도는 **초기 데이터 적재 도구**다. 서버 기동은 데이터를 넣지 않는다.

명령은 둘이고 적재 내용과 순서는 같다. 다른 것은 **접속 설정을 어디서 읽는가**와 **기본값**뿐이다.

| 명령 | 대상 | 접속 설정 원본 | 기본 적재 대상 |
| --- | --- | --- | --- |
| `seedLocal` | 로컬 PostgreSQL | `src/main/resources/application-local.yml`과 그 환경변수 | 공용 시드 + 부하 테스트 회원 2,000명 + 부하 회차 8개 |
| `seedProd` | AWS RDS PostgreSQL | `SPRING_DATASOURCE_*` 환경변수 **뿐** | 공용 시드(공연 데이터)만 |

```text
로컬 : 서버 기동 완료  →  .\gradlew.bat seedLocal  →  개발 · 부하 테스트
운영 : 테이블 준비 완료(배포/Flyway)  →  .\gradlew.bat seedProd
```

**테이블 생성과 데이터 적재는 별개 작업이다.** 이 도구는 어느 쪽에서도 테이블을 만들거나 지우거나
초기화하지 않고, 기존의 불완전한 데이터를 자동으로 고치지도 않는다. `seedProd`는 **이미 준비된
테이블에 데이터를 넣는 명령**이다.

로컬 프로파일은 운영과 같은 Flyway migration으로 스키마를 만든다 — **서버를 재시작해도 데이터가
남는다.** PostgreSQL 데이터는 Docker 볼륨에 보존된다. 시드는 데이터 이관 도구가 아니다.

## 구성

| 경로 | 내용 |
| --- | --- |
| `sql/kopis-curated.sql` | 공용 KOPIS 큐레이티드 시드 데이터 |
| `src/main/java/` | 시드 실행 프로그램(`com.ticket.seed.SeedMain`, 첫 인자 `local` 또는 `prod`. 공통 본체는 `SeedProgram`) |
| `src/test/java/` | 시드 테스트 (`.\gradlew.bat seedTest`) |
| `src/test/resources/sql/` | 테스트용 최소 시드 SQL |
| `kopis/` | KOPIS 수집·검증·날짜 재배치 도구 ([kopis/README.md](kopis/README.md)) |

`seed/src/main/java`는 서비스와 **별개의 Gradle source set**(`seedMain`)이다. 그래서

- 서비스 `bootJar`에 시드 실행 코드와 시드 SQL이 들어가지 않는다
  (`.\gradlew.bat verifySeedNotInBootJar`가 실제 jar를 열어 확인한다),
- `TicketApplication`을 띄우지 않아 웹 서버·Redis·OAuth 설정이 필요하지 않다,
- Spring Modulith가 시드를 업무 모듈로 탐지하지 않는다(`com.ticket.ModularityTests`).

## 사전 조건

1. **테이블이 이미 있어야 한다.** 시드는 테이블을 만들거나 지우지 않는다 — 없으면 없는 테이블
   목록을 출력하고 적재를 시작하기 전에 실패한다. 로컬은 local 프로파일 기동이, 운영은 배포가
   만든다. 둘 다 같은 Flyway migration이다.
2. **접속 설정의 원본이 명령마다 다르다.** 아래 "로컬 실행" / "운영 실행"을 본다.
3. Node/Python은 `kopis/` 도구에만 필요하다. 적재 명령에는 필요하지 않다.

## 로컬 실행

```powershell
.\gradlew.bat seedLocal
```

```bash
./gradlew seedLocal
```

**접속 설정의 원본은 `src/main/resources/application-local.yml`의 `spring.datasource.*` 하나다.**
`seedLocal`은 YAML의 `${환경변수:기본값}`도 해석하므로 앱과 같은 접속 설정을 사용한다.
`docker-compose-local.yml`의 PostgreSQL을 기본으로 사용하며, 실제 접속 정보가 기본값과 다르면
`SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`를 설정한다.
적재 중에는 앱의 쓰기·주문 만료 worker를 중지하고, 적재 완료 뒤 개발이나 부하 테스트를 시작한다.

성공하면 작업별 결과를 출력하고 종료 코드 `0`으로 끝난다. 실패하면 원인을 요약하고 `0`이 아닌
코드로 끝난다. 접속 비밀번호는 출력하지 않는다.

## 운영 실행

운영 DB에 넣는 것은 **사람이 자기 PC에서 직접 실행하는 작업**이다. 배포 파이프라인이나 서버
기동이 대신 하지 않는다.

```powershell
$env:SPRING_DATASOURCE_URL = "jdbc:postgresql://<RDS endpoint>:5432/ticket?sslmode=verify-full&sslrootcert=C:/certs/global-bundle.pem"
$env:SPRING_DATASOURCE_USERNAME = "<계정>"
$env:SPRING_DATASOURCE_PASSWORD = "<비밀번호>"
.\gradlew.bat seedProd
```

```bash
SPRING_DATASOURCE_URL=... SPRING_DATASOURCE_USERNAME=... SPRING_DATASOURCE_PASSWORD=... ./gradlew seedProd
```

- 변수 이름은 prod 프로파일(`application-prod.yml`)이 쓰는 것과 같다. **세 값 중 하나라도 없으면
  적재를 시작하기 전에 실패한다** — 로컬 프로파일 YAML로 대체하지 않는다. 운영에 넣으려던
  데이터가 조용히 로컬 DB에 들어가는 것이 이 도구에서 가장 나쁜 결과다.
- `sslrootcert`는 실행 PC에서 읽을 수 있는 AWS RDS CA bundle의 경로다. 서버 컨테이너의 경로와
  다를 수 있다. PC에서 RDS로 접근 가능한 네트워크도 준비한다. 비밀번호는 저장소에 넣지 않는다.
- 확인 범위는 **실제로 접속한 스키마**다. PostgreSQL의 소문자 식별자를 처리하며 다른 스키마의 동명
  테이블을 준비된 것으로 오인하지 않는다.
- 접속 대상과 작업 결과를 출력하되 비밀번호와 URL 안의 자격증명은 가린다.
- 웹 서버·Redis·OAuth 설정은 필요하지 않다.

### IntelliJ에서 실행 설정 만들기

1. **Run / Debug Configurations → `+` → Gradle**
2. **Run** 칸에 `seedProd`, **Gradle project**는 `ticket`
3. **Environment variables**에 아래 셋을 넣는다.

   ```text
   SPRING_DATASOURCE_URL=jdbc:postgresql://<RDS endpoint>:5432/ticket?sslmode=verify-full&sslrootcert=C:/certs/global-bundle.pem
   SPRING_DATASOURCE_USERNAME=<계정>
   SPRING_DATASOURCE_PASSWORD=<비밀번호>
   ```

4. 저장한다. **실행 설정 파일(`.run/*.xml`)을 저장소에 커밋하지 않는다** — 자격증명이 함께
   커밋된다. 이 설정은 각자 자기 PC에만 둔다.

옵션을 함께 주려면 **Run** 칸에 이어 적는다.

```text
seedProd -Dseed.load-test-members.count=100
```

### 운영에 테스트 회원·부하 공연을 추가할 때

운영 기본값은 **공연 데이터만** 적재한다(`seed.load-test-members.count=0`,
`seed.load-test-fixture.performance-count=0`). 필요할 때만 명시해서 켠다.

```powershell
.\gradlew.bat seedProd -Dseed.load-test-members.count=100 -Dseed.load-test-fixture.performance-count=2
```

### 적재하는 것

작업 순서가 곧 계약이다(공용 시드가 먼저 `GRADES` 코드를 만들고 부하 픽스처가 그것을
재사용한다. 배경 주문은 공용 회차와 회원을 읽는다). 데이터 적재 작업마다 자기 트랜잭션이 있고,
앞 작업이 실패하면 뒤 작업은 실행하지 않는다. PostgreSQL에서는 마지막으로 identity 시퀀스를
테이블의 최대 ID 이상으로 맞춘다. 원본 SQL과 부하 픽스처가 ID를 직접 지정하므로 이 보정 없이 앱을
재개하면 자동 생성 ID가 충돌할 수 있다. 시퀀스 보정은 롤백되지 않으며 앱의 쓰기가 중지된 상태에서 실행한다.

| 작업 | 내용 | `seedLocal` 기본값 | `seedProd` 기본값 |
| --- | --- | --- | --- |
| 공용 시드 | `sql/kopis-curated.sql`의 카테고리·장르·공연자·공연장·공연·회차·좌석·등급·가격·회차좌석·판매정책 | 적재 | 적재 |
| 예매 종료 공연 조회수 낮추기 | 표시 판매가 끝난 공용 공연의 `view_count`를 100분의 1로 줄여 인기순 목록 뒤로 보낸다. 10,000 미만은 이미 낮춘 것으로 보고 건너뛴다 | 실행 | 실행 |
| 부하 테스트 픽스처(표준) | 고정 ID 대역(`910000001~`)의 전용 공연 1개, 회차, 전용 물리 좌석(회차당 2,000석) | 회차 8개 | **0개(만들지 않음)** |
| 부하 테스트 픽스처(대형) | 고정 ID 대역(`920000001~`)의 전용 공연 1개, 회차, 전용 물리 좌석(회차당 15,000석, 체조경기장급). 수용량 측정 기준 | **0개** | **0개(만들지 않음)** |
| 부하 테스트 회원 | `loadtest{n}@test.com` | 2,000명 | **0명(만들지 않음)** |
| 배경 주문 이력 | 공용 회차에 나눠 붙이는 과거 주문(`ORDERS`·`ORDER_SEATS`). CONFIRMED·EXPIRED·CANCELED만 | **0건** | **0건** |

부하 테스트 회원은 **비밀번호 없이** 만든다. 앱의 가입·로그인은 소셜(OAuth2) 전용이고, 형제 저장소
`gatling-test`는 로그인 대신 회원 ID를 `sub`로 서명한 합성 access token(`JWT_SECRET`)을 쓴다. 회원 ID는
DB identity가 정하므로 부하 테스트에는 적재 뒤 `MEMBERS`에서 조회한 실제 ID를 넘긴다. 이미 있는
이메일은 건너뛰므로 다시 실행해도 기존 회원의 ID는 바뀌지 않는다.

### 조정할 수 있는 값

`-D`로 넘긴다. 지정하지 않으면 위 기본값을 쓴다.

| 프로퍼티 | 설명 |
| --- | --- |
| `seed.load-test-members.count` | 부하 테스트 회원 수 |
| `seed.load-test-fixture.performance-count` | 표준 부하 회차 수(회차당 좌석 2,000행이 늘어난다) |
| `seed.load-test-fixture.large-performance-count` | 대형 부하 회차 수(회차당 좌석 15,000행이 늘어난다) |
| `seed.background-orders.count` | 배경 주문 수. 공용 회차마다 같은 수로 나눈다 |
| `seed.sql-path` | 공용 시드 SQL 경로 |
| `seed.jdbc-url` / `seed.jdbc-username` / `seed.jdbc-password` | **검증용 임시 DB에만 쓴다.** 지정하면 로컬 프로파일·환경변수 대신 이 값으로 접속한다 |

```powershell
.\gradlew.bat seedLocal -Dseed.load-test-members.count=200
```

### 운영 규모를 가정한 적재(회원 100만·주문 500만)

빈 주문 테이블로 재면 인덱스가 없는 조회도 빠르게 보인다. 그래서 수용량 측정 전에 운영 규모를 가정한 이력을 넣는다
(가정은 [Core 수용량](../docs/core-capacity.md)의 측정 조건이다).

```powershell
.\gradlew.bat seedProd -Dseed.load-test-members.count=1000000 -Dseed.background-orders.count=5000000 -Dseed.load-test-fixture.large-performance-count=20
```

- 측정은 대형(15,000석) 회차로 한다. Queue batch는 회차마다 적용되므로 입장률은 가장 큰 회차에서도 버텨야 하고,
  좌석 상태 응답은 좌석 수에 비례한다. 회차 20개는 예시다. 사다리·좁히기([Core 수용량](../docs/core-capacity.md#측정-순서)
  5단계)과 예열·재현·진단이 실행마다 새 회차를 쓰므로, 모자라면 숫자를 올려 다시 실행한다.
- **배경 주문은 공용 회차에만 붙는다.** 부하 픽스처 회차(`910000001~`, `920000001~`)에 주문이 있으면 측정 사용자가 비즈니스 거절을 받는다.
- **PENDING을 만들지 않는다.** 만료 worker가 배경 주문을 처리하면 측정과 무관한 쓰기가 섞인다.
- **CONFIRMED는 RESERVED 좌석에만 붙는다.** RESERVED 좌석 하나에 확정 주문 하나다. 나머지는 만료 65%·취소 35%다.
- 주문 ID는 `800000000000 + 회차ID × 100000 + n`이고 `created_by = 'LOAD_TEST_BACKGROUND'`다. 정리할 때 이 기준을 쓴다.
- 회차 하나가 한 트랜잭션이다. 배경 주문이 이미 있는 회차는 건너뛰므로, 끊기면 같은 명령을 다시 실행해 이어 넣는다.
  **처음 넣은 뒤 주문 수를 바꿔도 이미 넣은 회차는 그대로다.**
- PostgreSQL 대량 적재 후에는 필요에 따라 `ANALYZE orders, order_seats, members`로 통계를 갱신한다.
- 결제·티켓·선점 이력은 만들지 않는다. 측정 경로가 읽지 않는 테이블이다.
- 넣기 전에 DB 남은 용량을 확인한다.

규모 측정(2026-10-01, 개발 PC, PostgreSQL 전환 전 로컬 DB 기준, 공용 시드 포함 전체 실행): 133초, 파일 4.1GB.
공용 회차 1,809개에 주문 500만 건(CONFIRMED 31만·EXPIRED 305만·CANCELED 164만), 주문 좌석 700만 행이 들어갔다.
원격 DB는 네트워크 왕복이 회차마다 세 번 있어 더 오래 걸린다.

## 반복 실행

같은 명령을 여러 번 실행해도 정상적으로 적재된 데이터를 중복 생성하지 않는다. 작업마다 이미
적재됐는지 먼저 판정한다.

- **공용 시드**: 시드 SQL의 리터럴 INSERT 개수에서 테이블별 기대 행 수를 계산해 전부 비교한다.
  전부 비었으면 적재하고, 전부 기대값과 같으면 건너뛴다. 시드 SQL에 새로 수집한 행이 더해졌으면
  그 행만 더한다(아래 "새로 수집한 공연 더하기").
- **부하 테스트 픽스처**: 공연장·공연·물리 좌석은 처음 한 번만 만들고, 회차는 요청 수까지 모자란 것만 더한다.
  이미 있는 회차(쓴 회차 포함)는 건드리지 않는다. 더한 회차의 판매 기간은 더한 시각부터 30일이다.
- **배경 주문**: 배경 주문이 이미 있는 회차는 건너뛴다.
- **부하 테스트 회원**: 이미 있는 이메일만 건너뛰고 없는 것만 만든다.

### 새로 수집한 공연 더하기

운영 공연을 갱신하는 경로다. [kopis/README.md](kopis/README.md)로 새 공연을 시드 SQL에 병합한 뒤 같은 명령
(`seedProd`)을 실행하면, 리터럴 INSERT의 키(첫 컬럼: `id`, 판매정책은 `performance_id`)가 DB에 없는 행만 넣고
뒤쪽 `INSERT ... SELECT`로 새 공연장 좌석·새 회차 등급·회차좌석을 만든다. 이미 있는 행은 건드리지 않는다
(예매 이력·좌석 상태가 그대로 남는다). 커밋 전 관계 검증은 처음 적재와 같다.

새 행만 더하는 조건은 둘이다. 하나라도 어긋나면 아래 "일부만 적재된 상태"로 실패한다.

- DB의 공용 행(부하 픽스처 대역 제외)이 전부 시드 SQL에 있다. 공연장 좌석은 템플릿을 복제해 만들므로 비교하지 않는다.
- 시드 SQL에 DB에 없는 행이 하나 이상 있다.

### 일부만 적재된 상태

**실패로 알리고 멈춘다.** 자동으로 지우거나 채워 넣지 않는다. 어떤 테이블이 기대값과 얼마나
어긋났는지 표로 출력한다.

```text
공용 시드가 일부만 적재된 상태입니다. 자동으로 지우거나 채워 넣지 않습니다.

    SHOW_GENRES                            기대      586 / 실제      300  불일치
필요한 조치
  1. 접속 대상과 일부만 적재된 원인을 확인하세요. 운영 데이터는 자동으로 삭제하지 않습니다.
  2. 폐기 가능한 로컬 DB라면 새 DB에 migration을 적용한 뒤 seedLocal을 다시 실행하세요.
```

표에는 공용 시드 테이블이 모두 나온다. 위는 한 줄만 옮긴 예다. 문구의 원본은 `CuratedSeedLoader`다.

공용 시드 적재는 하나의 트랜잭션이라 중간에 실패하면 전부 되돌아간다. 앞 작업이 커밋된 뒤 뒤
작업이 실패하면 어디까지 남았는지를 작업별 결과에 그대로 출력한다.

### 커밋 전 관계 검증

개수 비교만으로는 부족하다. 기대 행 수 자체를 "이미 만들어진 좌석"에서 계산하면 **좌석이 아예 없는
공연장은 기대값에서도 빠져** 기대값과 실제값이 사이좋게 0이 된다 — 누락이 정상 적재로 보인다.

그래서 공용 시드는 적재 트랜잭션 안에서, **커밋하기 전에** 관계 자체를 확인한다
(`CuratedSeedVerifier`). 하나라도 어긋나면 예외를 던져 적재 전체를 되돌린다.

- 모든 공용 공연장에 물리 좌석이 있는가
- 모든 공용 회차에 회차좌석이 있는가 / 그 수가 공연장 좌석 수와 같은가
- 회차좌석의 물리 좌석이 그 공연의 공연장에 속하는가
- 회차좌석의 등급이 같은 회차의 `PERFORMANCE_GRADES`이고 단가가 그 등급 가격과 같은가
- 모든 공용 회차에 예매 판매정책이 있는가

### 문장 순서

공용 SQL 끝에는 "실행 시점에 존재하는 행"만 대상으로 삼는 집합 기반 `INSERT ... SELECT`(공연장별 좌석
복제, 회차별 등급·가격·회차좌석)가 모여 있고, 그 앞에 마커 주석 `-- @seed-splice`가 있다. 리터럴 INSERT는
전부 이 마커 앞에 둔다. 파일은 그대로 실행된다 — 적재할 때 문장을 고치지 않는다.

첫 `INSERT ... SELECT` 뒤에 리터럴 INSERT가 있으면 `CuratedSeedStatements`가 **적재를 시작하기 전에**
실패로 만든다. 과거에 이 순서가 깨져 공연장 179개가 좌석을 하나도 받지 못했고, 그 공연장의 공연
198개·회차 662개에 회차좌석이 생성되지 않았다.

## 검증

```powershell
.\gradlew.bat seedTest
```

`seedTest`는 서비스 `test`에 딸려 돌지 않는다. `check`와 CI(`ci.yml`)가 함께 돌린다.

각 테스트가 고정하는 것은 `seed/src/test/java`의 테스트와 그 Javadoc이 원본이다.

테스트는 **실제 개발 DB와 실제 운영 DB를 건드리지 않는다.** 테스트 JVM 하나가 임시 PostgreSQL 18 컨테이너
(`support.SeedTestDatabase`)를 띄우고, 테스트마다 새 schema에 현재 서비스 migration으로 스키마를 만든다. 시드 SQL은
entity가 읽지 않는 컬럼도 직접 INSERT하므로, entity 매핑으로 만든 스키마로는 실제 DB와 어긋난다. 테스트용 스키마
생성은 테스트 소스(`support.AppSchema`)에만 있다 — 시드 프로그램에는 테이블을 만드는 기능이 없다.

시드 테스트는 Docker가 필요하다. Docker가 없으면 실패한다.

## 시드 데이터 최신화

KOPIS에서 신규 공연을 받아 `sql/kopis-curated.sql`에 누적 추가하는 방법은
[kopis/README.md](kopis/README.md)를 본다. 수집과 DB 적재는 별개 작업이다 — 수집 도구는 SQL
파일만 고치고, DB에 넣는 것은 `seedLocal` / `seedProd`가 한다. 이미 적재된 DB에는 새로 더한 행만
들어간다([새로 수집한 공연 더하기](#새로-수집한-공연-더하기)).

수집 도구는 생성한 블록을 위 마커 앞에 끼워 넣는다. 손으로 추가할 때도 같은 규칙을 따른다 — 파일 끝에
이어 붙이면 좌석 없는 공연장이 생긴다.

### 운영 공연 갱신 절차

시드 SQL의 공연 날짜는 고정값이라 몇 달이 지나면 운영 목록이 예매 종료 공연으로 찬다. 그때 아래 순서로 새 공연을
더한다. 기존 공연·주문·좌석 상태는 건드리지 않는다.

1. **현황 확인.** 운영 `GET /api/v1/shows?size=100&sort=latest`를 끝까지 넘겨 예매 중·오픈 예정·예매 종료 수를 센다.
   상태는 `saleStartDate`·`saleEndDate`와 현재 시각으로 판정한다.
2. **수집.** `KOPIS_SERVICE_KEY`를 환경변수에 두고, ticket 저장소 루트에서 미리보기 뒤 병합한다.
   기간은 실행일부터 몇 달 뒤까지다. 판매 시작이 공연 한 달 전이라, 기간이 길수록 오픈 예정 공연이 몇 달에 걸쳐 차례로 열린다.

   ```powershell
   node seed/kopis/fetch-kopis.mjs --target 100 --from 20261113 --to 20270513 --dry-run
   node seed/kopis/fetch-kopis.mjs --target 100 --from 20261113 --to 20270513
   ```

3. **추가분 점검.** 새 `SHOWS` 행의 `start_date`가 실행일보다 앞선 공연을 찾는다. 상시 공연(예: 2023년부터 공연 중)은
   수집 도구가 회차를 시작일 근처 과거에 만들어 바로 예매 종료로 보인다. 그 공연의 `SHOWS`·`SHOW_GENRES`·`PERFORMANCES`·
   `BOOKING_PERFORMANCE_SALES_POLICIES` 행을 지운다(공연장·공연자 행은 남겨도 된다).
4. **검증.** `node --test "seed/kopis/*.test.mjs"`와 `.\gradlew.bat seedTest`를 돌린다. 운영과 비슷한 데이터가 있는
   로컬 DB가 있으면 `seedLocal`로 추가 적재해 보고, 한 번 더 실행해 늘지 않는지 본다.
5. **운영 적재.** [운영 실행](#운영-실행)대로 `seedProd`를 실행한다. RDS는 VPC 안에 있어 EC2를 거치는 SSH 터널로 접속하고,
   터널 끝이 `127.0.0.1`이면 인증서 호스트 이름이 맞지 않으므로 `sslmode=require`를 쓴다. 결과에
   "새로 수집한 행을 더했습니다"가 나와야 한다. "일부만 적재된 상태"가 나오면 아무것도 들어가지 않은 것이다.
   같은 실행에서 "예매 종료 공연 조회수 낮추기"가 지난 갱신 뒤 끝난 공연의 조회수를 낮춘다. 인기순 목록은 조회수만 보므로
   이 단계가 없으면 끝난 공연이 목록 앞에 남는다. 새 공연을 넣지 않을 때도 `seedProd`만 다시 실행하면 이 단계가 돈다.
6. **화면 확인.** 1단계의 수를 다시 센다. 프론트는 목록 페이지를 5분 동안 캐시(`revalidate = 300`)하므로 적재 직후 몇 분은
   옛 화면이 보일 수 있다.

수집한 SQL은 커밋해 둔다. 운영 DB와 시드 SQL이 어긋나면 다음 갱신의 추가 적재가 "일부만 적재된 상태"로 멈춘다.

**실행 기록**

| 날짜 | 수집 기간 | 더한 공연 | 결과 |
| --- | --- | --- | --- |
| 2026-11-13 | 2026-11-13 ~ 2027-05-13 | 99개(콘서트 41·뮤지컬 27·연극 31), 회차 284개, id 493~592 중 상시 공연 568 제외 | 운영 적재 32초. 예매 중 46 → 72, 오픈 예정 1 → 73, 예매 종료 448 그대로. 같은 날 예매 종료 공연 조회수 낮추기를 추가로 실행 |
