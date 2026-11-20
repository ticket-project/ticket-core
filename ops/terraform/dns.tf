# 켜면 세 주소를 ALB로, 끄면 원래 A 레코드로 되돌린다(E-10, 2026-11-17).
# 측정 도구(Gatling)는 인증서 이름인 https://oneticket.site로 보내므로 켤 때 DNS가 ALB를 가리켜야 한다.
locals {
  cloudflare_zone_id = "b8640dfdbff79e01ea5bd35eb1d5ace7" # oneticket.site

  # off_ip: 2026-11-16 ECS로 바꾸기 전 옛 EC2 주소다. Core 옛 EC2(52.78.178.36)는 2026-11-19에 종료했다.
  # 끌 때 무엇을 가리킬지는 아직 정하지 않아 값을 그대로 둔다.
  # 처음에는 손으로 만든 레코드를 import 블록으로 가져왔다. 2026-11-19 켜기 apply가 A → CNAME 교체 중(지운 뒤 만들기 전) 끊겨 세 레코드가
  # 모두 사라졌고 옛 ID로 import가 실패했다. 그 뒤로 레코드는 Terraform이 만들고 상태로만 관리한다.
  dns_records = {
    apex        = { name = "oneticket.site", off_ip = "52.78.178.36", proxied = false }
    queue       = { name = "queue.oneticket.site", off_ip = "13.124.84.53", proxied = false }
    queue_state = { name = "queue-state.oneticket.site", off_ip = "13.124.84.53", proxied = true } # /state 캐시
  }
}

resource "cloudflare_dns_record" "this" {
  for_each = local.dns_records

  zone_id = local.cloudflare_zone_id
  name    = each.value.name
  type    = var.on ? "CNAME" : "A"
  content = var.on ? aws_lb.this[0].dns_name : each.value.off_ip
  proxied = each.value.proxied
  # 프록시를 쓰면 1(자동)만 된다. 켤 때 프록시 없는 주소는 60초로 둬 바꾼 값이 빨리 퍼지게 한다.
  ttl = var.on && !each.value.proxied ? 60 : 1
}
