### Task 2: `shipping-service`

**Files:**
- Create: toàn bộ `shipping-service/` như ở Cấu trúc file
- Modify: `pom.xml` (module)

**Interfaces:**
- Consumes: `OrderSellerConfirmed` trên `order-events` (chỉ đọc `orderId`); `Topics.SHIPPING_EVENTS` (Task 1).
- Produces: `ShipmentDispatched`, `ShipmentDelivered` trên `shipping-events` (payload ở Global Constraints). Job `ShipmentJob.runDue(): int` trả số vận đơn đã chuyển trạng thái.

- [ ] **Step 1: Tạo module.**
  - `pom.xml` giống payment-service của 4a: `common`, webmvc, data-jpa, flyway, actuator, security, kafka, postgresql; test: testcontainers postgres và kafka, kafka-test.
  - `application.yml` theo khuôn payment:
    - `server.port: 8086`;
    - group `shipping-service`;
    - producer `acks: all`, `enable.idempotence`, `max.block.ms: 5000`;
    - `spring.task.scheduling.pool.size: 4`;
    - các thuộc tính `marketplace.shipping.*` ở Global Constraints.
  - `V1__create_shipments.sql`:

  ```sql
  CREATE TABLE shipments (
      order_id      UUID        PRIMARY KEY,      -- one shipment per order: creating it is idempotent
      status        VARCHAR(16) NOT NULL,         -- SCHEDULED | IN_TRANSIT | DELIVERED
      tracking_code VARCHAR(32),
      dispatch_at   TIMESTAMPTZ NOT NULL,
      deliver_at    TIMESTAMPTZ,                  -- set when dispatched
      created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
      updated_at    TIMESTAMPTZ NOT NULL DEFAULT now()
  );
  CREATE INDEX idx_shipments_due ON shipments (dispatch_at) WHERE status = 'SCHEDULED';
  CREATE INDEX idx_shipments_delivery_due ON shipments (deliver_at) WHERE status = 'IN_TRANSIT';
  ```

  Cộng bảng `outbox` và `processed_messages`, chép đúng định nghĩa ở `payment-service/.../V2__payment_attempts_and_messaging.sql`.

- [ ] **Step 2: Viết test hỏng `ShippingTests`.**
  - Cấu hình: `poll-interval=1h`, `dispatch-delay=1h`, `delivery-delay=1h`, `marketplace.kafka.retry-interval=100ms`. Test tự đặt `dispatch_at` hoặc `deliver_at = now()` rồi gọi `runDue()`. Helper gửi `order-events` với payload là một snapshot đơn đầy đủ (chép dạng `OrderSnapshot`), để kiểm tra luôn việc bỏ qua field lạ.
  - Test:
    - `sellerConfirmed_createsScheduledShipment_dueAfterTheDispatchDelay`: có dòng `SCHEDULED`, `dispatch_at` trong khoảng `now()+1h ± 1 phút`, chưa có message nào.
    - `otherOrderEvents_areIgnored`: `OrderPaid` và `OrderPlaced` không tạo dòng nào.
    - `dueShipment_isDispatched_thenDelivered`:
      1. `runDue()` thì thành `IN_TRANSIT`; `tracking_code` khớp `^MP[0-9A-F]{10}$`; `deliver_at` đã được đặt; có một `ShipmentDispatched` với đúng mã;
      2. đặt `deliver_at = now()`, `runDue()` thì thành `DELIVERED` và có một `ShipmentDelivered` với cùng mã.
    - `sellerConfirmedTwiceUnderNewMessageIds_createsOneShipment`: gửi hai message-id khác nhau rồi `runDue()`. Có 1 dòng, 1 `ShipmentDispatched`.
    - `dispatchJob_twoRunnersAtOnce_publishOnce`: 20 vận đơn đến hạn; hai thread gọi `runDue()` cùng lúc. Tổng hai kết quả bằng 20; `shipping-events` có đúng 20 `ShipmentDispatched`, không trùng `orderId`.
    - `malformedOrderEvent_goesToDlt`: `OrderSellerConfirmed` thiếu `orderId` thì vào `order-events-dlt`.
    - `health_isOpen_andNothingElseIs`.

- [ ] **Step 3: Chạy test, phải hỏng.**
  Run: `./mvnw -B -pl shipping-service -am test`
  Expected: FAIL (chưa có class).

- [ ] **Step 4: Cài đặt.**
  - `SellerConfirmedListener`: theo khuôn `ChargeCommandListener`, ghi bằng `INSERT … ON CONFLICT (order_id) DO NOTHING`.
  - `ShipmentJob.runDue()`, `@Scheduled(fixedDelayString = "${marketplace.shipping.poll-interval}")`:
    - lấy tối đa 50 dòng đến hạn bằng `FOR UPDATE SKIP LOCKED`, xử lý cả hai loại đến hạn (`SCHEDULED` có `dispatch_at <= now()`, `IN_TRANSIT` có `deliver_at <= now()`);
    - mỗi vận đơn một transaction: chuyển trạng thái, có điều kiện `WHERE status = <trạng thái cũ>`, rồi append outbox cùng transaction;
    - khi dispatch: `deliver_at = now() + delivery-delay`.

- [ ] **Step 5: Chạy test, phải qua.**
  Run: `./mvnw -B -pl shipping-service -am verify`
  Expected: PASS.

- [ ] **Step 6: Commit.**

  ```bash
  git add pom.xml shipping-service
  git commit -m "feat(shipping): shipments from OrderSellerConfirmed, dispatched and delivered on a timer through the outbox"
  ```

---

