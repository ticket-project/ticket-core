# 켜면 세 주소를 ALB로, 끄면 원래 A 레코드로 되돌린다(E-10, 2026-11-17).
# 측정 도구(Gatling)는 인증서 이름인 https://oneticket.site로 보내므로 켤 때 DNS가 ALB를 가리켜야 한다.
locals {
  cloudflare_zone_id = "b8640dfdbff79e01ea5bd35eb1d5ace7" # oneticket.site

  # off_ip: 옛 EC2(꺼 둠) 주소. 2026-11-16 ECS로 바꾸기 전 값이다.
  dns_records = {
    apex        = { id = "0e7ff60a9f0d3f9c5a0c630490a6b1f5", name = "oneticket.site", off_ip = "52.78.178.36", proxied = false }
    queue       = { id = "fd6cb9ec8f43dfab3292e5da7d244d88", name = "queue.oneticket.site", off_ip = "13.124.84.53", proxied = false }
    queue_state = { id = "21ad4fdd9fdc44d3a1dcea46cc5313ce", name = "queue-state.oneticket.site", off_ip = "13.124.84.53", proxied = true } # /state 캐시
  }
}

import {
  for_each = local.dns_records
  to       = cloudflare_dns_record.this[each.key]
  id       = "${local.cloudflare_zone_id}/${each.value.id}"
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
