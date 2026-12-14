# ECS 인프라(Terraform)

콘솔에서 손으로 만든 ECS 환경([손 구성 순서](../../docs/plans/ecs-manual-setup.md))을 2026-11-16에 가져왔다. 결정은 [수평 확장 결정](../../docs/plans/scale-out-decisions.md)의 E-3·E-4가 원본이다.

```bash
terraform init
terraform apply -var on=true    # 켠다: NAT·ALB·Redis 생성, RDS 시작, 서비스 개수 복원
terraform apply -var on=true -var core_count=2    # Core 2대로 켠다(최대 4)
terraform apply -var on=true -var queue_api_count=1    # queue-api도 띄운다(Core만 잴 때는 0)
terraform apply -var on=true -var core_count=2 -var core_canary=true    # Core 한 대를 두 버전 비교용으로(scripts/ab-deploy.sh)
terraform apply -var on=true -var loadgen_count=1    # 부하 발생기도 켠다(Core 측정 1, queue·함께 측정 3, 빼면 0이라 꺼진다)
terraform apply -var on=false   # 끈다: NAT·ALB·Redis 삭제, 서비스·서버 0, RDS 정지
```

### 운영 DB에 접속하기

RDS는 공개 접속이 꺼져 있다. VPC 안의 서버를 거치는 SSM 포트 포워딩으로 이 PC의 15432에 끌어온다(열린 포트 없이 IAM 권한으로만).
ECS를 켜 둔 동안은 misc 서버로도 되지만, ECS를 끈 채 DB만 볼 때는 DB 중계 서버 `ticket-db-relay`(`dbrelay.tf`, t4g.nano)를 쓴다.
이 서버는 늘 있고, 켜고 끄기는 콘솔에서 한다(Terraform은 켜짐 상태를 건드리지 않는다).

1. EC2 콘솔에서 `ticket-db-relay`를 **시작**한다. ECS가 꺼져 있으면 RDS 콘솔에서 `ticket-core-db`도 **시작**한다(5~10분).
2. 터널을 연다. 이 창은 켜 둔다. 서버를 시작한 직후 1~2분은 SSM에 등록되지 않아 실패할 수 있다.

   ```bash
   aws ssm start-session --region ap-northeast-2 --target "$(terraform output -raw db_relay_instance_id)" \
     --document-name AWS-StartPortForwardingSessionToRemoteHost \
     --parameters "host=$(terraform output -raw rds_endpoint),portNumber=5432,localPortNumber=15432"
   ```

3. 다른 창에서 붙는다: `psql "host=127.0.0.1 port=15432 dbname=ticket_core_db user=loadtest_ro sslmode=require"`.
   둘러볼 때는 읽기 전용 `loadtest_ro`(비밀번호 SSM `/ticket/prod/loadtest/DB_PASSWORD`)를 쓴다. 앱 계정은 `/ticket/prod/core/SPRING_DATASOURCE_PASSWORD`.
4. 다 보면 `ticket-db-relay`를 **중지**한다. ECS가 꺼져 있으면 `ticket-core-db`도 **중지**한다(켜 둔 RDS는 요금이 나가고 7일 규칙도 같다).

- 서버는 공개 서브넷에 공인 IP로 뜨지만 들어오는 규칙이 없다. NAT가 없어도 SSM 에이전트가 AWS에 닿게 하려는 것이다.
- 서버 ID는 바뀌지 않는다. 공인 IP는 시작할 때마다 바뀌지만 SSM은 서버 ID로 찾으므로 상관없다.
- Terraform으로 처음 만들거나 다시 만들면 켜진 채로 뜬다. 쓰지 않으면 바로 중지한다.

- 상태 파일은 S3 `ticket-tfstate-850213989711`에 있다(버전 관리, 잠금 파일).
- RDS(생성·삭제)·ACM 인증서·ECR·SSM 비밀값(REDIS_HOST 제외)·CloudFront 배포는 Terraform 밖이다. Cloudflare DNS 주소는 `dns.tf`가
  관리한다. `oneticket.site`는 켜든 끄든 CloudFront를 가리키고, ALB를 가리키는 이름(`origin`·`queue`·`queue-state`)은 켤 때 만들고 끌 때 지운다.
- CloudFront 배포(`EJOPHMIO77QH5`)는 늘 켜 두고 `origin.oneticket.site`로 ALB에 닿는다. 설정값은 [설계](../../docs/plans/cdn-public-gets.md)에 있다.
- 켤 때 Redis는 새로 만들어져 빈 상태로 시작하고, 주소는 SSM `/ticket/prod/{core,queue}/REDIS_HOST`가 따라간다.
- 태스크 정의의 내용(이미지·환경 변수)은 Core `ops/ecs/ticket-be.json`, queue `deploy/ecs/*.json`이 원본이고 배포 workflow가 등록한다.
  꺼져 있을 때 workflow는 등록만 하고(ALB가 없으면 AWS가 서비스 갱신을 거절한다), `on=true`로 켜면 Terraform이 서비스를 이름별
  최신 태스크 정의로 맞춘다. 꺼 둘 때는 서비스의 지금 버전을 그대로 둔다.
- GitHub 배포 역할(`ticket-core-deploy`, `ticket-queue-deploy`)과 OIDC 공급자는 `github.tf`에 있고 꺼 둘 때도 남는다. 두 저장소의 배포
  workflow는 저장소 secret `AWS_ACCOUNT_ID`로 역할 ARN을 만든다.
- 끈 뒤에도 ECS 서버가 남으면 직접 끈다. 11-16~18에는 NAT가 먼저 지워져 ECS 에이전트가 끊긴 탓에 서버가 남았고, 지금은 `ecs-drain.ps1`이 막는다(아래 끄기):
  `aws autoscaling terminate-instance-in-auto-scaling-group --instance-id <id> --should-decrement-desired-capacity`, 이어서 종료 대기 훅을 `complete-lifecycle-action --lifecycle-hook-name ecs-managed-draining-termination-hook --lifecycle-action-result CONTINUE`로 넘긴다.
- RDS는 멈춘 지 7일이 지나면 AWS가 다시 켠다. 그 전에 `apply -var on=false`를 다시 실행한다.
- 데몬 Datadog Agent 태스크 정의(`datadog-agent`)는 `ecs.tf`가 등록한다(2026-11-17까지는 콘솔로 등록한 1번 버전).
  꺼 둘 때도 남고, 켤 때 데몬 서비스가 Terraform이 등록한 버전을 쓴다.
- RDS·Redis 점검 전용 Datadog 에이전트(`datadog-checks.tf`, E-12-5)는 켤 때 misc 서버에 하나 뜬다. Redis 점검은 바로 돌고,
  postgres 점검은 SSM SecureString `/ticket/prod/datadog/POSTGRES_PASSWORD`(11/12에 만든 읽기 전용 `datadog` DB 계정의 비밀번호)가
  있을 때만 켜진다. 넣는 법: `aws ssm put-parameter --name /ticket/prod/datadog/POSTGRES_PASSWORD --type SecureString --value <비밀번호>`
  (셸 기록에 남지 않게 콘솔에서 넣어도 된다). 넣은 뒤 다음 `apply -var on=true`부터 반영된다.
- 수용량 측정 도구(`run-step.ps1 -Ecs`)는 misc 서버를 거치는 SSM 포트 포워딩으로 Core 지표와 DB를 읽는다. 그래서 RDS가 ECS 서버 보안 그룹의 5432를 받는다(`rds_from_ecs_host`). 절차는 [운영 측정](../../.agents/skills/core-capacity/production.md)의 "ECS 운영".

## 켜고 끄는 순서와 시간

켜기(`on=true`, apply 약 5분 + 서비스 안정까지 약 5분):

1. 동시에 시작: NAT(1~2분), ALB·리스너(2~3분), Redis 두 개(4~5분, 가장 길다), RDS 시작(멈춰 있었으면 수 분, `rds.tf`가 AWS CLI로 켜고 기다린다. 이 PC에 AWS CLI가 필요하다). 부하 발생기는 `on`과 따로 `loadgen_count`로 켠다(`loadgen.tf`).
2. ALB를 가리키는 DNS 레코드는 ALB가 생기면 바로 만든다. 꺼진 동안 그 이름을 조회한 DNS 서버는 "없음" 응답을 30분(SOA 최소 TTL)까지
   기억할 수 있어, 서비스보다 먼저 만들어 두는 편이 낫다. 서비스가 안정된 뒤에도 `https://oneticket.site`가 원본 오류를 내면 이 때문이다.
3. 위가 모두 끝나면(REDIS_HOST SSM 생성, RDS available 포함) 서비스 개수를 올린다(`ecs.tf`의 `depends_on`).
   태스크는 시작할 때 SSM 비밀값을 읽고 Core는 DB에 붙으므로, 이 순서가 아니면 시작에 실패하고 ECS가 다시 시도한다(2026-11-17 15:01).
4. apply가 끝난 뒤에도 서버가 뜨고(약 2분) 태스크가 대상 그룹에서 healthy가 되기까지(Core 최대 약 5분) 걸린다.
   apply는 이걸 기다리지 않는다. 측정 전에 `aws ecs wait services-stable --cluster ticket --services ticket-be`로 확인한다.

끄기(`on=false`): RDS 정지를 요청한 뒤 서비스가 0이 되고(정지가 끝나기를 기다리지 않는다. Core readiness는 DB를 보지 않아 그사이
태스크가 교체되지 않는다), 그다음 ALB·NAT 경로·REDIS_HOST·Redis를 지운다. Redis 삭제가 가장 길어 10분 안팎 걸린다.

끌 때 `terraform_data.ecs_drain`이 지워지며 `ecs-drain.ps1`을 돌린다: 서비스를 0으로(기다리지 않음) → ECS 서버의 축소 보호를
풀고 ASG 원하는 수를 0으로 → 종료 대기 훅(`ecs-managed-draining-termination-hook`)을 스크립트가 직접 CONTINUE로 넘기며 서버가 다
빠질 때까지 기다린다(보통 1~2분, 최대 10분). 끌 때는 태스크를 옮길 곳이 없어 ECS 드레인을 기다리지 않는다. ECS 드레인은 에이전트가
NAT로 ECS API에 닿아야 하는데 Terraform은 NAT를 서비스보다 먼저 지워(2026-11-18 끄기 로그) 서버가 남았다(용량 지표가 22분 동안 100).
스크립트는 ECS와 통신하지 않으므로 NAT와 순서를 맞추지 않는다. 실패하면 apply가 멈추니 원인을 보고 다시 apply한다.
