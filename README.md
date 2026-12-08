# Marketplace microservices

[![CI](https://github.com/Solo-Knowledge/marketplace-microservices/actions/workflows/ci.yml/badge.svg)](https://github.com/Solo-Knowledge/marketplace-microservices/actions/workflows/ci.yml)

Dự án portfolio về thiết kế hệ phân tán bằng Java: một sàn thương mại điện tử nhiều người bán, bắt đầu từ modular monolith rồi tách dần thành microservice, mỗi bước xuất phát từ một vấn đề cụ thể. Xem [thiết kế và lộ trình](docs/superpowers/specs/2026-12-08-marketplace-microservices-design.md).

**Trạng thái:** Giai đoạn 1/8 — modular monolith, module Catalog (shop, sản phẩm).

Java 25 · Spring Boot 4.1 · PostgreSQL 18 · Flyway · Testcontainers · Docker Compose

## Chạy nhanh

Chỉ cần Docker (có Docker Compose).

```bash
docker compose up --build
```

Ở một terminal khác, kiểm tra end-to-end (cần `curl` và `jq`):

```bash
bash scripts/smoke.sh
```

API chạy ở `http://localhost:8080`; cổng 8080 và 5432 phải đang trống. Muốn đổi mật khẩu database, sao chép `.env.example` thành `.env` trước lần chạy đầu tiên (PostgreSQL chỉ đặt mật khẩu khi tạo volume).

Dừng: `docker compose down` (thêm `-v` để xoá cả dữ liệu).

## Phát triển

Cần JDK 25 và Docker (test dùng PostgreSQL thật qua Testcontainers). Maven không cần cài, đã có Maven Wrapper.

```bash
docker compose up -d postgres            # chỉ chạy database
./mvnw -pl monolith spring-boot:run      # chạy app
./mvnw verify                            # build và test
```

Nếu đã đặt mật khẩu trong `.env`, hãy `export POSTGRES_PASSWORD=...` trước khi chạy app bằng Maven (Maven không đọc `.env`).

## API

| Method | Path | Thành công | Lỗi |
|---|---|---|---|
| POST | `/api/shops` | 201 | 400, 409 (slug trùng) |
| GET | `/api/shops?page&size&sort` | 200 | 400 (sort sai) |
| GET | `/api/shops/{id}` | 200 | 400, 404 |
| PUT | `/api/shops/{id}` | 200 (chỉ đổi tên) | 400, 404 |
| DELETE | `/api/shops/{id}` | 204 | 404, 409 (còn sản phẩm) |
| POST | `/api/products` | 201 | 400, 404 (shop không tồn tại) |
| GET | `/api/products?shopId&page&size&sort` | 200 | 400 |
| GET | `/api/products/{id}` | 200 | 400, 404 |
| PUT | `/api/products/{id}` | 200 (không đổi shop) | 400, 404 |
| DELETE | `/api/products/{id}` | 204 | 404 |

- Phân trang: mặc định `size=20`, `sort=createdAt,desc`, tối đa 100 phần tử mỗi trang.
- Lỗi trả về dạng `application/problem+json` (RFC 9457); lỗi validation có thêm danh sách `errors` theo từng field.

Request mẫu: [http/catalog.http](http/catalog.http) (cú pháp VS Code REST Client).

## Tiến hoá

- **Giai đoạn 1:** một app Spring Boot, một database, module Catalog chia package theo bounded context để giai đoạn 2 kiểm tra ranh giới module mà không phải dời file.
