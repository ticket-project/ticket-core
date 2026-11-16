resource "aws_subnet" "private_2c" {
  vpc_id            = local.vpc_id
  availability_zone = "ap-northeast-2c"
  cidr_block        = "172.31.80.0/20"
  tags              = { Name = "ticket-ecs-private-2c" }
}

resource "aws_subnet" "private_2a" {
  vpc_id            = local.vpc_id
  availability_zone = "ap-northeast-2a"
  cidr_block        = "172.31.96.0/20"
  tags              = { Name = "ticket-ecs-private-2a" }
}

resource "aws_route_table" "private" {
  vpc_id = local.vpc_id
  tags   = { Name = "ticket-ecs-private-rt" }
}

resource "aws_route_table_association" "private_2a" {
  subnet_id      = aws_subnet.private_2a.id
  route_table_id = aws_route_table.private.id
}

resource "aws_route_table_association" "private_2c" {
  subnet_id      = aws_subnet.private_2c.id
  route_table_id = aws_route_table.private.id
}

# 무료. ECR 이미지 층을 NAT 대신 이 길로 받는다.
resource "aws_vpc_endpoint" "s3" {
  vpc_id            = local.vpc_id
  service_name      = "com.amazonaws.${local.region}.s3"
  vpc_endpoint_type = "Gateway"
  route_table_ids   = [aws_route_table.private.id]
  tags              = { Name = "ticket-s3-endpoint" }
}

# 💰 켜 둔 시간만큼 요금. on=false면 지운다.
resource "aws_eip" "nat" {
  count  = local.on
  domain = "vpc"
}

resource "aws_nat_gateway" "this" {
  count         = local.on
  allocation_id = aws_eip.nat[0].id
  subnet_id     = local.public_subnet_2c
  tags          = { Name = "ticket-nat" }
}

resource "aws_route" "private_internet" {
  count                  = local.on
  route_table_id         = aws_route_table.private.id
  destination_cidr_block = "0.0.0.0/0"
  nat_gateway_id         = aws_nat_gateway.this[0].id
}
