# oneticket.site는 켜든 끄든 CloudFront를 가리킨다. ALB를 가리키는 이름은 켤 때 만들고 끌 때 지운다(E-10).
# 측정 도구(Gatling)는 인증서 이름인 https://oneticket.site로 보낸다. 꺼진 동안에는 CloudFront가 원본에 닿지 못해 오류를 낸다.
# 끈 동안 옛 EC2 주소를 가리키지 않는다. 종료한 EC2의 공인 IP는 AWS 공용 풀로 돌아가 다른 계정에 갈 수 있고, 그 IP를 받은 쪽이
# 이 도메인으로 응답하고 인증서까지 받을 수 있다(#334).
# 꺼진 동안 지운 이름을 조회한 DNS 서버는 "없음" 응답을 SOA 최소 TTL(1800초)까지 기억할 수 있다. 켠 직후 그 이름이 늦게 보이면 이 때문이다.
locals {
  cloudflare_zone_id = "b8640dfdbff79e01ea5bd35eb1d5ace7" # oneticket.site

  # 처음에는 손으로 만든 레코드를 import 블록으로 가져왔다. 2026-11-19 켜기 apply가 A → CNAME 교체 중(지운 뒤 만들기 전) 끊겨 세 레코드가
  # 모두 사라졌고 옛 ID로 import가 실패했다. 그 뒤로 레코드는 Terraform이 만들고 상태로만 관리한다.
  # target: 가리킬 곳. cdn은 늘 켜 두는 CloudFront, alb는 켤 때만 있는 ALB다. origin은 CloudFront가 ALB에 닿는 이름이다.
  # CloudFront 배포는 Terraform 밖에서 한 번 만들어 늘 켜 둔다(docs/plans/cdn-public-gets.md).
  cdn_domain_name = "dm1jnmdr3gn66.cloudfront.net" # 배포 EJOPHMIO77QH5

  dns_records = {
    apex        = { name = "oneticket.site", proxied = false, target = "cdn" }
    origin      = { name = "origin.oneticket.site", proxied = false, target = "alb" }
    queue       = { name = "queue.oneticket.site", proxied = false, target = "alb" }
    queue_state = { name = "queue-state.oneticket.site", proxied = true, target = "alb" } # /state 캐시
  }
}

resource "cloudflare_dns_record" "this" {
  for_each = { for key, record in local.dns_records : key => record if var.on || record.target == "cdn" }

  zone_id = local.cloudflare_zone_id
  name    = each.value.name
  type    = "CNAME"
  content = each.value.target == "cdn" ? local.cdn_domain_name : aws_lb.this[0].dns_name
  proxied = each.value.proxied
  # 프록시를 쓰면 1(자동)만 된다. 프록시 없는 이름은 60초로 둬 켤 때 새로 만든 값이 빨리 퍼지게 한다.
  ttl = each.value.proxied ? 1 : 60
}
