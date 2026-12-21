### Task 6: Script đo, và index theo kết quả đo

**Files:**
- Create: `scripts/measure-read-lag.sh`, `scripts/measure-order-search.sh`; có điều kiện: `V2__seller_read_indexes.sql`
- Modify: `.github/workflows/ci.yml` (thêm `scripts/measure-*.sh` vào `paths-ignore`)

**Interfaces:**
- Produces:
  - `measure-read-lag.sh [N=50]` in `READ LAG: n=<N> p50=<ms> p95=<ms> max=<ms>`.
  - `measure-order-search.sh [ORDERS=1000000]` in một bảng Markdown mỗi bộ index, rồi `SEARCH MEASURED`.

- [ ] **Step 1: `measure-read-lag.sh`.** Chuẩn bị shop, sản phẩm, giỏ như `pending-to-reserved.sh`. Mỗi vòng: ghi `$EPOCHREALTIME` ngay khi `POST /api/checkout` trả lời, gọi `GET /api/orders/{id}` liên tục không nghỉ tới khi `200` (hạn 10 s), ghi khoảng cách; chờ giỏ rỗng rồi nghỉ 0,5 s. In kèm thời gian trung vị của một lời gọi `GET` đã thành công: đó là độ phân giải của phép đo.

- [ ] **Step 2: `measure-order-search.sh`.** Dữ liệu nằm ở database `order_query_bench`, tách hẳn khỏi dữ liệu demo:
  1. `CREATE DATABASE order_query_bench OWNER order_query` (xoá cái cũ nếu có).
  2. Chạy một container từ image của service, để Flyway tự dựng schema thật:

     ```bash
     docker compose run -d --no-deps --name "${COMPOSE_PROJECT_NAME:-mp}-oq-bench" -p 8091:8090 \
       -e SPRING_DATASOURCE_URL=jdbc:postgresql://postgres:5432/order_query_bench \
       -e SPRING_KAFKA_LISTENER_AUTO_STARTUP=false order-query
     ```

     Phải tắt listener: nếu không, container này vào group `order-query-service` và lấy mất event của service thật.
  3. Sinh dữ liệu bằng `generate_series`: một shop 100.000 đơn của `seller1`, một shop 1.000 đơn của `seller2`, phần còn lại chia đều cho các shop 1.000 đơn của người bán giả. `seller_id` của hai shop đầu là `sub_of` token thật. Ngày đặt trải đều 365 ngày; 80% có `paid_at`; mỗi đơn 1–3 dòng hàng. `search_text` tính bằng đúng biểu thức của `OrderProjection`. Trong shop lớn, từ `áo` có ở khoảng một nửa số đơn, từ `hiem7731` ở đúng 10 đơn, `khongco` không có ở đâu. Cuối cùng `VACUUM (ANALYZE)`.
  4. Đo qua HTTP ở cổng 8091 (`curl -w '%{time_total}'`), 5 lần làm nóng rồi 100 lần tuần tự cho mỗi dòng: không lọc, từ hiếm, từ phổ biến, từ không khớp, hai từ (`ao hiem7731`), tổng quan 30 ngày, tổng quan 366 ngày; ở shop lớn và shop nhỏ. Ghi p50, p95, max. Bất kỳ phản hồi nào khác `200` là hỏng.
  5. Lặp bước 4 cho ba bộ index, luôn `DROP INDEX IF EXISTS` hai index dưới đây trước mỗi bộ: `V1` (không thêm gì); `trigram` là `CREATE INDEX idx_orders_search ON orders USING gin (search_text gin_trgm_ops)`; `paid` là `CREATE INDEX idx_orders_shop_paid ON orders (seller_id, shop_id, paid_at) INCLUDE (total) WHERE paid_at IS NOT NULL`. In kèm kích thước index và `idx_scan` của nó (`pg_stat_user_indexes`): 0 nghĩa là PostgreSQL không chọn nó.
  6. `trap` luôn xoá container và database.

- [ ] **Step 3: Chạy thử rồi chạy thật** trên stack `mp7b`.
  Run: `bash scripts/measure-read-lag.sh 5 && bash scripts/measure-order-search.sh 20000`, rồi cả hai với giá trị mặc định.
  Expected: `READ LAG: …`, `SEARCH MEASURED`; `docker ps -a` và `psql -l` không còn gì của phép đo. Với 20.000 đơn, shop lớn thu nhỏ còn 10% tổng số.

- [ ] **Step 4: Quyết định index.** Giữ một index khi nó đưa một dòng từ trượt thành đạt mục tiêu (tìm kiếm p95 < 200 ms, tổng quan p95 < 500 ms ở shop lớn), **hoặc** giảm ít nhất một nửa p95 của một dòng; và không làm dòng nào khác chậm hơn 20%. Index nào được giữ thì vào `V2__seller_read_indexes.sql`, comment nêu lý do; không index nào đạt thì không tạo file. Có V2 thì chạy lại `./mvnw -B -pl order-query-service -am test` (PASS) và đo lại một lần với đúng schema đó.

- [ ] **Step 5: Commit.** `perf(order-query): measure read lag and seller queries on a million orders` (nêu trong thân commit index nào được giữ hay bỏ, kèm số).

---

