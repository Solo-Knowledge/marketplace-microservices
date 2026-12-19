### Task 8: Bốn số liệu bỏ ngỏ

**Files:**
- Modify: `docs/journal/phase-6-observability-and-resilience.md`; code chỉ khi bằng chứng chỉ vào đó

Quy trình cho mỗi mục, theo superpowers:systematic-debugging: tái hiện, đo, kết luận. Mỗi mục trong journal có đúng bốn phần: hiện tượng, bằng chứng, kết luận, việc đã làm. **Không sửa khi chưa có bằng chứng.** Cách sửa quá 50 dòng hoặc đổi thiết kế thì ghi thành đề xuất, không làm trong giai đoạn này.

- [ ] **Step 1: D3, p99 `PENDING` → `RESERVED`.** Trong lúc chạy baseline, xem `marketplace_outbox_unsent`. Nếu nó vượt 100 cùng lúc p99 tăng thì nghi vấn đúng. Cách sửa dự kiến: `OutboxPublisher.publishBatch` chạy tiếp ngay khi lô vừa gửi đủ 100 dòng, tối đa 10 lô mỗi lượt, mỗi lô một transaction. Nó vẫn trả về tổng số dòng đã gửi. Test: `publishBatch_moreThanOneBatch_sendsThemAllInOrder` (250 dòng, một lần gọi trả 250, đúng thứ tự `seq`). Đo lại baseline và so.

- [ ] **Step 2: D2, độ trễ K2.** Trong K2, đọc thread Tomcat và kết nối HikariCP đang chờ ở gateway, order, inventory. Mở ba trace chậm nhất của người thua và chỉ ra span chiếm thời gian. Lưu ý: thời gian chờ thread Tomcat nằm **trước** span của server, nên nó hiện ra là khoảng hở giữa span client của gateway và span server của order. Thử đúng một thay đổi cấu hình nhắm vào chỗ nghẽn đã thấy, mỗi phía chạy ba lần.

- [ ] **Step 3: D4, Order bị `kill`.** Chạy phần 2 của `demo-outage-recovery.sh` năm lần, ghi thời gian, cùng log `rebalance` của order và log group coordinator của Kafka. So với `session.timeout.ms` đang có hiệu lực. Nếu nghi vấn đúng, ghi rõ phần nào là chờ session timeout, phần nào là khởi động. Rút ngắn session timeout có giá của nó (service chậm bị đuổi khỏi group), nên chỉ ghi đề xuất.

- [ ] **Step 4: D1, `GET /api/cart` treo.** Kết hợp kết quả Task 2 với một lần K3 rồi baseline ngay sau khi dựng stack. Tìm trong Tempo các request tới `/api/cart` dài hơn 2 s. Không có thì ghi: lỗi ở lời gọi lấy token đã được tái hiện bằng test và đã sửa; triệu chứng gốc không xuất hiện trong lần chạy này. Không ghi "đã giải quyết" nếu chưa thấy nó xảy ra rồi biến mất.

- [ ] **Step 5: Kiểm tra và commit.** Mỗi lần sửa code là một commit riêng, kèm test.

  Run: `./mvnw -B verify && bash scripts/smoke.sh`
  Expected: BUILD SUCCESS, `SMOKE OK`.

  ```bash
  git add docs/journal scripts/k6/results
  git commit -m "docs: what the traces and metrics say about the four unexplained figures"
  ```

