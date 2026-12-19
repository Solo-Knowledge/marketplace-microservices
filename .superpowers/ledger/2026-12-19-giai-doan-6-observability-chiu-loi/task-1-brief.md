### Task 1: Trace đi qua outbox

**Files:**
- Modify: `common/pom.xml`, `common/src/main/java/com/marketplace/common/tracing/TraceContexts.java`, `common/src/main/java/com/marketplace/common/messaging/OutboxConfiguration.java`
- Keep as drafted: `Outbox`, `OutboxPublisher`, `OutboxMetrics`, `KafkaErrorHandling`, `TracingConfiguration`
- Test: `common/src/test/java/com/marketplace/common/tracing/TraceContextsTests.java` (mới), `OutboxTests.java`, `ConsumerTests.java`

**Interfaces:**
- Produces (class `TraceContexts`):
  - `@Nullable String current()`
  - `@Nullable String continuing(@Nullable String stored)`: ngữ cảnh hiện tại nếu cùng trace với `stored`, nếu không thì trả `stored`
  - `void continueIn(@Nullable String stored, String spanName, Runnable work)`
  - `@Nullable Span startSpan(@Nullable String stored, String name, Span.@Nullable Kind kind, @Nullable Instant startedAt)`
  - `@Nullable String traceparent(Span span)`, `void tagCurrent(String key, String value)`
- Produces: `Outbox.append(topic, key, type, payload)` dùng trace hiện tại; bản năm tham số nhận thêm `@Nullable String traceContext`.

- [x] **Step 1: Sửa lỗi biên dịch.** `Span.Kind` chỉ có `SERVER`, `CLIENT`, `PRODUCER`, `CONSUMER`. Đổi tham số `kind` của `startSpan` thành `Span.@Nullable Kind` (`null` nghĩa là span nội bộ, không gọi `builder.kind`), và `continueIn` truyền `null`.

  Run: `./mvnw -B -q test-compile`
  Expected: thoát 0.

- [x] **Step 2: Thấy test hiện có đang đỏ.**

  Run: `./mvnw -B -pl common test`
  Expected: FAIL, 13 lỗi `No qualifying bean of type '…TraceContexts'` ở `OutboxTests` và `ConsumerTests`.

- [x] **Step 3: Thêm `@Import(TracingConfiguration.class)` vào `OutboxConfiguration`.** Ai bật outbox thì có đủ thứ nó cần, không phụ thuộc vào việc app quét package nào. Còn lại, làm cùng Step 4: sửa comment "Tests run without tracing beans" ở `TracingConfiguration`: `@SpringBootTest` chỉ tắt việc xuất trace, `Tracer` vẫn có.

  Run: `./mvnw -B -pl common test`
  Expected: PASS.

- [ ] **Step 4: Viết `TraceContextsTests`.** Dùng `@SpringBootTest` với một app nhỏ chỉ import `TracingConfiguration`.

  ```java
  static final String STORED = "{\"traceparent\":\"00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01\"}";
  static final String TRACE_ID = "0af7651916cd43dd8448eb211c80319c";

  @Test void current_withoutASpan_isNull()                    // assertThat(traces.current()).isNull()
  @Test void continueIn_runsTheWorkInTheStoredTrace()         // inside: traces.current() contains TRACE_ID, and a span id other than b7ad6b7169203331
  @Test void continueIn_workThrows_rethrowsTheSameException() // isSameAs(thrown)
  @Test void continuing_insideTheSameTrace_returnsTheCurrentContext()   // contains TRACE_ID, isNotEqualTo(STORED)
  @Test void continuing_insideAnotherTrace_returnsTheStoredContext()    // isEqualTo(STORED)
  @ParameterizedTest @NullSource @ValueSource(strings = {"", "not json", "{}", "{\"traceparent\":\"x\"}", "{\"traceparent\":5}"})
  void unreadableContext_runsTheWorkUntraced(String stored)   // work ran once, nothing thrown
  ```

  Chuỗi có dạng `a-b-c-d` nhưng không phải trace id hợp lệ cũng phải chạy được: thêm `"{\"traceparent\":\"a-b-c-d\"}"` vào danh sách.

- [ ] **Step 5: Thêm vào `OutboxTests`.** Thêm dependency scope test `org.springframework.boot:spring-boot-micrometer-tracing-test` và `io.opentelemetry:opentelemetry-sdk-testing` (cả hai có phiên bản trong BOM của Boot). Đặt `@AutoConfigureTracing` lên class, thêm bean `InMemorySpanExporter`, đặt `management.tracing.sampling.probability=1.0`.

  ```java
  @Test void publishBatch_tracedRow_sendsTraceparentOfTheSameTrace()
  // header "traceparent" contains TRACE_ID; exported span "outbox Type0" has kind PRODUCER, that trace id,
  // and its start equals the row's created_at (within 1 ms)
  @Test void publishBatch_untracedRow_hasNoTraceparentHeader()
  @Test void publishBatch_notAcknowledged_exportsNoSpan()
  // Kafka paused: publishBatch() == 0 and no span; after resume and a successful publish: exactly one span
  @Test void metrics_reportUnsentRowsAndTheAgeOfTheOldest()
  // one row with created_at = now() - 60 s: unsent == 1.0, oldest.age in [60, 70]; after publishing both are 0.0
  ```

  Span được xuất theo lô, nên chờ bằng Awaitility.

- [ ] **Step 6: Thêm vào `ConsumerTests`:** `malformedPayload_incrementsTheDeadLetterCounter`. Counter `marketplace.dead.letters` với tag `topic=test-events` tăng đúng 1.

- [ ] **Step 7: Chạy và commit.**

  Run: `./mvnw -B -pl common test`
  Expected: PASS.

  ```bash
  git add common/pom.xml common/src/main/java/com/marketplace/common/tracing common/src/main/java/com/marketplace/common/messaging common/src/test
  git commit -m "feat(common): traces follow a message through the outbox; outbox and dead-letter metrics"
  ```

