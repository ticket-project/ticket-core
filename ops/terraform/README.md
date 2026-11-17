# ECS 인프라(Terraform)

콘솔에서 손으로 만든 ECS 환경([손 구성 순서](../../docs/plans/ecs-manual-setup.md))을 2026-11-16에 가져왔다. 결정은 [수평 확장 결정](../../docs/plans/scale-out-decisions.md)의 E-3·E-4가 원본이다.

```bash
terraform init
terraform apply -var on=true    # 켠다: NAT·ALB·Redis 생성, RDS 시작, 서비스 개수 복원
terraform apply -var on=true -var core_count=2    # Core 2대로 켠다(최대 4)
terraform apply -var on=true -var queue_api_count=1    # queue-api도 띄운다(Core만 잴 때는 0)
terraform apply -var on=false   # 끈다: NAT·ALB·Redis 삭제, 서비스·서버 0, RDS 정지
```

- 상태 파일은 S3 `ticket-tfstate-850213989711`에 있다(버전 관리, 잠금 파일).
- RDS·ACM 인증서·ECR·SSM 비밀값·Cloudflare DNS는 Terraform 밖이다. 켜면 DNS를 ALB 주소(`terraform output alb_dns_name`)로 직접 바꾼다.
- 켤 때 Redis는 새로 만들어져 빈 상태로 시작하고, 주소는 SSM `/ticket/prod/{core,queue}/REDIS_HOST`가 따라간다.
- 태스크 정의의 내용(이미지·환경 변수)은 Core `ops/ecs/ticket-be.json`, queue `deploy/ecs/*.json`이 원본이고 배포 workflow가 등록한다.
  꺼져 있을 때 workflow는 등록만 하고(ALB가 없으면 AWS가 서비스 갱신을 거절한다), `on=true`로 켜면 Terraform이 서비스를 이름별
  최신 태스크 정의로 맞춘다. 꺼 둘 때는 서비스의 지금 버전을 그대로 둔다.
- GitHub 배포 역할(`ticket-core-deploy`, `ticket-queue-deploy`)과 OIDC 공급자는 `github.tf`에 있고 꺼 둘 때도 남는다. 두 저장소의 배포
  workflow는 저장소 secret `AWS_ACCOUNT_ID`로 역할 ARN을 만든다.
- 끈 뒤 30분이 지나도 ECS 서버가 남으면(2026-11-16에 용량 공급자가 0대로 줄이지 않았다) 직접 끈다:
  `aws autoscaling terminate-instance-in-auto-scaling-group --instance-id <id> --should-decrement-desired-capacity`, 이어서 종료 대기 훅을 `complete-lifecycle-action --lifecycle-hook-name ecs-managed-draining-termination-hook --lifecycle-action-result CONTINUE`로 넘긴다.
- RDS는 멈춘 지 7일이 지나면 AWS가 다시 켠다. 그 전에 `apply -var on=false`를 다시 실행한다.
- 데몬 Datadog Agent 태스크 정의(`datadog-agent`)는 `ecs.tf`가 등록한다(2026-11-17까지는 콘솔로 등록한 1번 버전).
  꺼 둘 때도 남고, 켤 때 데몬 서비스가 Terraform이 등록한 버전을 쓴다.
- RDS·Redis 점검 전용 Datadog 에이전트(`datadog-checks.tf`, E-12-5)는 켤 때 misc 서버에 하나 뜬다. Redis 점검은 바로 돌고,
  postgres 점검은 SSM SecureString `/ticket/prod/datadog/POSTGRES_PASSWORD`(11/12에 만든 읽기 전용 `datadog` DB 계정의 비밀번호)가
  있을 때만 켜진다. 넣는 법: `aws ssm put-parameter --name /ticket/prod/datadog/POSTGRES_PASSWORD --type SecureString --value <비밀번호>`
  (셸 기록에 남지 않게 콘솔에서 넣어도 된다). 넣은 뒤 다음 `apply -var on=true`부터 반영된다.
- 수용량 측정 도구(`run-step.ps1 -Ecs`)는 misc 서버를 거치는 SSM 포트 포워딩으로 Core 지표와 DB를 읽는다. 그래서 RDS가 ECS 서버 보안 그룹의 5432를 받는다(`rds_from_ecs_host`). 절차는 [운영 측정](../../.agents/skills/core-capacity/production.md)의 "ECS 운영".
