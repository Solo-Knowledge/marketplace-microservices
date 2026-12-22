# Thiết kế: Giai đoạn 8 — Monitor realtime và benchmark sức chịu tải

- Ngày: 2026-12-22
- Trạng thái: đã duyệt (2026-12-22)
- Liên quan: [thiết kế tổng](2026-12-08-marketplace-microservices-design.md) (4, 6.5, 6.6, 7 "Giai đoạn 8", 9), [thiết kế giai đoạn 6](2026-12-19-giai-doan-6-observability-chiu-loi-design.md) (3.4, 3.6 SLO, 3.7), [journal giai đoạn 5](../../journal/phase-5-concurrency-and-load.md), [journal giai đoạn 7](../../journal/phase-7-cqrs-read-model.md) (nhiễu của máy, container chạm `mem_limit`)

Tài liệu này **bổ sung hai mục tiêu** vào giai đoạn 8: monitor realtime cho hệ thống chạy trên Kubernetes, và benchmark sức chịu tải có report. Phần Kubernetes, Helm, contract test, CI đẩy image và README vẫn theo lộ trình ở mục 7 của thiết kế tổng; chúng sẽ có thiết kế riêng khi bắt đầu từng mốc. Tài liệu này chỉ nêu những gì phần đó phải cung cấp cho monitor và benchmark (mục 6). Kế hoạch chi tiết chỉ viết cho mốc đang làm (mục 8 của thiết kế tổng): kế hoạch của 8a viết sau khi phần Kubernetes của 8a có thiết kế; kế hoạch của 8b viết khi 8a xong *(quyết định của người viết)*.

## 1. Mục đích và lý do

Người làm dự án muốn **đo để biết, rồi đưa vào portfolio**:

- **Với hệ thống hiện tại, chịu được bao nhiêu user hoặc bao nhiêu request cùng lúc?**
- **Mỗi service xử lý được khối lượng bao nhiêu, service nào nghẽn trước?**

Và trong lúc hệ thống chạy, **nhìn được hiện trạng realtime** của nó.

Tới giờ dự án có 46 file kết quả k6 rải rác trong `scripts/k6/results/`, mỗi bài đo trả lời một câu hỏi về độ đúng (K2, K3) hay so trước/sau một thay đổi (baseline). Chưa bài nào trả lời "chịu được bao nhiêu". Số liệu phía service (CPU, pool, consumer lag) trong lúc đo chỉ được xem bằng mắt trên Grafana rồi chép tay vào journal, và chỉ số phía client (k6) không nằm cạnh chúng.

Giai đoạn 8 là chỗ hợp lý vì hệ thống chuyển lên k3d: có giới hạn CPU/RAM khai báo cho từng pod, có HPA, nên câu "một pod chịu được bao nhiêu" và "thêm replica thì được thêm bao nhiêu" mới có nghĩa.

## 2. Mục tiêu, phi mục tiêu, phản mục tiêu

**Mục tiêu**

- **Monitor realtime** trên k3d: một dashboard cho thấy trong vòng khoảng 10 s mỗi service đang có bao nhiêu pod, dùng bao nhiêu CPU/RAM so với limit, nhận bao nhiêu request, lỗi bao nhiêu, p95 bao nhiêu, consumer có bị tụt lại không, pod nào vừa restart hay bị OOM kill.
- **Hai kịch bản benchmark** *(người làm dự án chọn, 2026-12-22)*: hành trình trộn để đo sức chịu tải, và flash sale để xem hệ thống phản ứng với cơn dồn tải đột ngột.
- **Report tự sinh** sau mỗi lần chạy, ghép số liệu phía k6 và số liệu monitor ghi được trong đúng khoảng thời gian chạy, trả lời được hai câu hỏi ở mục 1 kèm điều kiện đo.
- Một report tổng hợp đưa vào README: con số sức chịu tải, service nghẽn trước, ảnh dashboard lúc đang chạy.

**Phi mục tiêu**

- Đo khả năng đăng nhập: token của user ảo được lấy trước khi bắt đầu đo, Keycloak không nằm trong con số.
- Cảnh báo (alert), lưu số liệu dài hạn, monitor cho production.
- Benchmark trên Docker Compose. Compose vẫn dùng để phát triển; mọi số sức chịu tải lấy trên k3d.
- Tối ưu để con số đẹp hơn. Giai đoạn này đo và chỉ ra chỗ nghẽn; sửa chỗ nghẽn là việc sau, trừ khi cách sửa nhỏ và được ghi rõ là đã sửa trước khi đo.
- Microbenchmark mức code (JMH).

**Phản mục tiêu** (kỹ thuật thì chạy, nhưng coi là thất bại)

- Một con số "N user" không kèm điều kiện: máy, commit, số replica, limit, tỉ lệ hành vi, ngưỡng SLO.
- Tính một mức tải là "chịu được" trong khi nghiệp vụ đã sai: bán vượt, đơn trùng, trừ tiền hai lần.
- Monitor ăn RAM đến mức làm lệch chính phép đo mà không ai biết.
- Kết luận "service X là chỗ nghẽn" không có số liệu đi kèm. "Chưa xác định được" là kết quả chấp nhận được.

## 3. Ràng buộc

- **Một máy**: WSL2, 16 nhân, khoảng 15 GB RAM. k3d, monitor và máy bắn tải (k6) chạy chung. Con số chỉ đúng "trên máy này", và report phải nói vậy.
- **Máy nhiễu**: journal giai đoạn 7 ghi load lên 6–10 khi WSL báo gần như rảnh (có thể do phía Windows, chưa kiểm chứng). Mỗi lần chạy phải ghi load average trước, trong và sau.
- **RAM là thứ quyết định con số**: journal giai đoạn 7 thấy inventory và order-query chạm `mem_limit` và dùng swap dưới tải. Trên k3d phải khai báo `requests`/`limits` rõ cho mọi pod, và report ghi chúng.
- **Kafka có 3 partition**: consumer của một topic không nhanh thêm khi có hơn 3 replica. Report nêu giới hạn này khi nói về scale.
- Mỗi giai đoạn một nhóm công nghệ chính (mục 4 của thiết kế tổng) → giai đoạn 8 tách mốc (mục 5).
- Repo công khai: report và số thô được commit, không chứa secret.

## 4. Cách tiếp cận

| Cách | Được | Mất |
|---|---|---|
| **A. Mở rộng stack đang có (chọn)**: `grafana/otel-lgtm` trên k3d, thêm `kube-state-metrics` và cAdvisor của kubelet; k6 ghi vào cùng Prometheus; script hỏi Prometheus theo khoảng thời gian chạy để sinh report Markdown | Ít RAM, cùng stack với Compose, tái dùng hai dashboard và SLO của giai đoạn 6 | Không phải bộ chuẩn của Kubernetes (không Operator, không ServiceMonitor) |
| B. `kube-prometheus-stack` cộng Tempo riêng | Bộ "đúng nghề" trên k8s, có sẵn dashboard cluster | Thêm khoảng 2–3 GB RAM *(ước lượng, chưa đo)*, lấy thẳng vào sức chịu tải đo được; hai stack monitor khác nhau cho Compose và k3d |
| C. Report chỉ từ phía k6 (web dashboard HTML của k6) | Rẻ nhất | Không có số liệu phía service, nên không trả lời được "service nào nghẽn" → bỏ |

Người làm dự án chọn **A** (2026-12-22). Lý do: trên máy này RAM quyết định con số, monitor càng nhẹ thì phép đo càng thật.

## 5. Chia mốc *(quyết định của người viết)*

- **8a — Kubernetes, Helm và monitor**: hệ thống chạy trên k3d bằng một lệnh; monitor realtime (mục 7).
- **8b — Benchmark và report**: hai kịch bản, hai lớp đo, report (mục 8–9).
- **8c — Contract test, CI đẩy image, hoàn thiện README**: như lộ trình cũ; README đưa kết quả của 8b vào.

Thời lượng ước tính *(đề xuất)*: 8a 3 tuần, 8b 2 tuần, 8c 2 tuần, thay cho 3 tuần của lộ trình cũ.

## 6. Phần Kubernetes phải cung cấp cho monitor và benchmark

Đây là yêu cầu lên thiết kế của 8a, không phải thiết kế của nó:

- Mọi pod có `resources.requests` và `resources.limits` cho CPU và RAM, đặt trong values của Helm để benchmark đổi được mà không sửa template.
- Số replica và HPA bật/tắt được theo từng service qua values (lớp 1 cần 1 replica cố định, lớp 2 cần HPA).
- Pod gửi OTLP tới monitor như ở Compose (`TELEMETRY_ENABLED`), kèm nhãn để biết số liệu đến từ pod nào (`k8s.pod.name` hoặc tương đương).
- Gateway được mở ra ngoài cluster để k6 chạy ngoài k3d gọi vào.
- Có cách đưa state về ban đầu giữa hai lần chạy (mục 8.4).
- Hạ tầng dùng chung (PostgreSQL, Kafka, Redis, Keycloak) chạy trong hay ngoài k3d là quyết định của 8a. Dù ở đâu, CPU và RAM của chúng phải hiện trên dashboard "Hệ thống" và có trong report, để "ai nghẽn trước" gọi tên được cả chúng *(quyết định của người viết; PostgreSQL một container là ứng viên nghẽn số một)*.
- HPA scale theo CPU (`metrics-server` có sẵn trong k3s), không thêm adapter cho số liệu tuỳ chỉnh *(quyết định của người viết)*.

## 7. Monitor realtime (8a)

### 7.1 Thành phần

- `grafana/otel-lgtm` (cùng phiên bản với Compose) chạy trong k3d, namespace riêng, cài bằng Helm như phần còn lại. RAM giới hạn như Compose (2 GiB); RAM thật của cả phần monitor được đo và ghi vào mọi report.
- `kube-state-metrics`: số replica mong muốn/hiện có, trạng thái HPA, restart, lý do container dừng (`OOMKilled`).
- cAdvisor của kubelet (k3s có sẵn): CPU, RAM, throttling theo container.
- Hai số liệu trên đi vào Prometheus của LGTM. Collector trong LGTM tự scrape hay thêm một collector riêng là việc của người làm (mục 11).

### 7.2 Dashboard

- Giữ hai dashboard của giai đoạn 6 ("Đơn hàng và Saga", "Service"), chạy được trên k3d.
- Thêm dashboard **"Hệ thống"** làm trang chủ khi chạy trên k3d. Mỗi service một dòng: số pod sẵn sàng / mong muốn, CPU so với limit, RAM so với limit, throttling, RPS, tỉ lệ `5xx`, p95, restart và OOM kill gần đây. Thêm consumer lag theo group, HikariCP pending, và trạng thái ba SLO hiện tại.
- Thêm dashboard **"Benchmark"**: phía k6 (VU, RPS, p95 theo bước, lỗi) đặt trên cùng trục thời gian với phía server, lọc theo mã lần chạy.
- **Realtime nghĩa là**: scrape và xuất số liệu mỗi 10 s (Micrometer đã xuất mỗi 10 s), dashboard tự làm mới mỗi 5–10 s, cửa sổ `rate` đủ ngắn để một thay đổi hiện ra trong khoảng 30 s. Dashboard hiện có làm mới 30 s và độ phân giải một phút (nợ của giai đoạn 6); trên k3d nợ này được trả.

## 8. Benchmark (8b)

### 8.1 Kịch bản S1: hành trình trộn

Mỗi user ảo là một người mua đã đăng nhập, lặp lại một hành động chọn theo tỉ lệ, rồi nghỉ một khoảng ngẫu nhiên *(tỉ lệ và thời gian nghỉ là đề xuất của người viết)*:

| Tỉ lệ | Hành động |
|---|---|
| 70% | Xem: danh sách sản phẩm, chi tiết một sản phẩm |
| 20% | Giỏ: thêm một sản phẩm vào giỏ, xem giỏ |
| 10% | Mua: checkout, chờ `RESERVED`, thanh toán, chờ `PAID`, xem đơn (đi qua Order Query) |

Thời gian nghỉ giữa hai hành động 1–3 s. Mỗi VU là một người mua riêng *(quyết định của người viết)*; với thời gian nghỉ này một VU không chạm rate limit của gateway (5 request/s mỗi người), nên rate limit giữ bật như thật và được ghi vào điều kiện. Tồn kho và số dư ví được seed dư cho số bậc tối đa, để hết hàng hay hết tiền không bao giờ trông như vỡ SLO. Mọi người mua đều thanh toán (để không đổ dồn đơn quá hạn vào `PaymentDeadlineJob`, xem nợ của giai đoạn 6).

**Tăng tải theo bậc**: bắt đầu từ một mức thấp, mỗi bậc thêm một số VU cố định và giữ đủ lâu để ổn định (đề xuất: 2 phút một bậc), tới khi một điều kiện dừng ở 8.3 xảy ra. Bước nhảy và số bậc tối đa do người làm chọn sau một lần chạy dò.

**Kết quả**: số VU đồng thời lớn nhất mà cả bậc vẫn đạt SLO, cùng RPS tổng và RPS từng loại hành động ở bậc đó. Đây là con số "N user cùng lúc" đưa vào portfolio, luôn kèm tỉ lệ hành vi ở trên.

### 8.2 Kịch bản S2: flash sale

Dựa trên K2 (một đợt sale, số suất nhỏ, nhiều người bấm "Mua ngay" trong khoảng một giây), chạy trên k3d với HPA bật cho Inventory.

K2 nguyên bản có thể không làm Inventory chạm ngưỡng CPU: đợt sale 90 s, 10 suất, phần lớn người thua bị Redis từ chối nhanh, còn pod JVM mới cần vài chục giây để sẵn sàng. **S2 được phóng to cho tới khi HPA scale** *(người làm dự án chọn, 2026-12-22)*: thêm người mua, kéo dài đợt sale, thêm suất, hoặc nhiều đợt sale nối nhau, tuỳ cái nào làm Inventory chạm ngưỡng. "HPA scale Inventory" vẫn là tiêu chí bắt buộc. Report ghi rõ S2 khác K2 ở những điểm nào, và mức phóng to nhỏ nhất đã làm HPA scale. Có thể chạy cùng lúc với một nền S1 ở mức tải thấp để thấy flash sale ảnh hưởng tới người dùng thường *(đề xuất, người làm quyết định sau khi chạy thử)*.

**Kết quả**: độ đúng của K2 (đúng số suất, không bán vượt); HPA phản ứng sau bao lâu và lên bao nhiêu replica; độ trễ người thắng/người thua trước, trong và sau khi scale; ảnh hưởng tới nền S1 nếu có. Đây cũng là tiêu chí "HPA scale Inventory khi chạy flash sale" của lộ trình cũ.

### 8.3 Ngưỡng "còn vận hành được" và điều kiện dừng

Dùng SLO của giai đoạn 6, tính riêng trong từng bậc:

| SLO | Ngưỡng |
|---|---|
| Checkout không `5xx` | ≥ 99,5% |
| Checkout trả lời dưới 250 ms | ≥ 95% |
| Đơn giữ được hàng trong 1 s | ≥ 95% |

Thêm hai ngưỡng cho phần không phải checkout *(đề xuất của người viết, chỉnh sau lần chạy dò)*: lỗi HTTP chung dưới 1%, và p95 của hành động "xem" dưới 250 ms.

Dừng tăng tải khi một bậc vỡ bất kỳ ngưỡng nào trên, hoặc khi một kiểm tra độ đúng thất bại, hoặc khi máy bắn tải dùng quá nhiều CPU (mục 8.5). Kiểm tra độ đúng sau mỗi lần chạy: không bán vượt, mỗi checkout tạo đúng một bộ đơn, số dư ví khớp với số đơn `PAID`. Lần chạy có kiểm tra độ đúng thất bại thì không có con số sức chịu tải; report ghi rõ là thất bại.

### 8.4 Hai lớp đo

- **Lớp 1, mỗi service 1 replica cố định, HPA tắt**: tìm sức chịu tải của một bộ pod và service nào chạm giới hạn trước (CPU ở limit, throttling, pool chờ, lag tăng, p95 vọt). Trả lời "mỗi service xử lý được bao nhiêu".
- **Lớp 2, HPA bật**: cho các service mà lớp 1 chỉ ra là chỗ nghẽn, cộng Inventory. `maxReplicas` bị chặn bởi RAM của máy và bởi 3 partition. Trả lời "cả hệ thống chịu được bao nhiêu khi được scale" và "scale thêm được bao nhiêu".

**Limit cố định**: con số chính lấy với một bộ `requests`/`limits` cố định, ghi trong report: RAM theo `mem_limit` hiện có của Compose, CPU chọn sau lần chạy dò rồi giữ nguyên cho mọi lần đo. Không chỉnh limit giữa các lần đo để tìm trần *(quyết định của người viết)*.

**Lặp và lấy trung vị**: mỗi kịch bản ở mỗi lớp chạy 3 lần, lấy trung vị, như cách đo chi phí telemetry ở giai đoạn 6 (3.7). Report ghi cả ba lần.

**Trạng thái ban đầu**: mỗi lần chạy bắt đầu từ cùng một trạng thái: database đã seed cùng một bộ dữ liệu, không còn đơn chờ hay message chờ từ lần trước. Report ghi số đơn và số sản phẩm có sẵn lúc bắt đầu. Cách đưa về trạng thái đó là việc của người làm (mục 11).

### 8.5 Máy bắn tải

k6 chạy trong Docker, ngoài k3d, gọi vào gateway. Report ghi CPU và RAM của container k6. Nếu k6 dùng quá một tỉ lệ đáng kể của máy (đề xuất: hơn 2 nhân), lần chạy được đánh dấu "máy bắn tải có thể là chỗ nghẽn". Người mua ảo được tạo trong Keycloak và nạp tiền vào ví trước khi đo, như `k2-flash-sale.sh` (`ensure_buyer`), với tiền tố tên riêng.

Token lấy trước khi đo phải sống hết lần chạy. Dùng một client Keycloak riêng cho benchmark với thời hạn access token dài hơn lần chạy dài nhất, không đổi client của người dùng thật; thay đổi này ghi vào điều kiện đo *(quyết định của người viết; cách đặt thời hạn theo client của Keycloak kiểm chứng lúc lập kế hoạch)*.

Trước khi chạy, chờ load average 1 phút xuống dưới một ngưỡng (K2 đang dùng 3), và ghi load lúc bắt đầu.

## 9. Report

### 9.1 Cách sinh

- k6 gắn mã lần chạy (`run_id`) vào mọi số liệu và ghi số liệu của nó vào Prometheus của LGTM. k6 có output cho Prometheus remote write và cho OpenTelemetry; **chưa kiểm chứng** cái nào chạy được với `grafana/k6` đang dùng và với Prometheus trong LGTM (Context7 chưa được cấp quyền trong lúc viết). Người làm kiểm tra lúc lập kế hoạch.
- Một script chạy cả lần đo: chờ máy rảnh, đưa state về ban đầu, chạy k6, chạy kiểm tra độ đúng, rồi hỏi Prometheus (HTTP API, `query_range`) cho đúng khoảng thời gian của từng bậc.
- Script lưu số thô đã hỏi được (JSON gọn, theo bậc và theo service) và sinh report Markdown từ đó, để sinh lại report được mà không cần chạy lại.
- Chỗ lưu: `docs/benchmarks/` cho report, số thô bên cạnh (tên file do người làm đặt, theo kiểu `<ngày>-<kịch bản>-<lớp>`). Kết quả k6 cũ trong `scripts/k6/results/` giữ nguyên.

### 9.2 Nội dung một report

1. **Kết luận ở đầu**: sức chịu tải (số VU, RPS), ngưỡng nào vỡ đầu tiên, ứng viên chỗ nghẽn.
2. **Điều kiện**: commit, ngày, máy (số nhân, RAM, load trước/trong/sau), phiên bản k3d, số replica, `requests`/`limits` từng service, RAM thật của phần monitor, CPU/RAM của k6, tỉ lệ hành vi, ngưỡng SLO, trạng thái ban đầu.
3. **Theo bậc**: VU, RPS, p95 từng loại hành động, tỉ lệ lỗi, ba SLO đạt hay không.
4. **Theo service, ở bậc cuối còn đạt và bậc đầu tiên vỡ**: RPS nhận, p95, CPU so với limit, throttling, RAM so với limit, HikariCP pending, consumer lag, restart/OOM, số replica.
5. **Biểu đồ**: VU và RPS theo thời gian; p95 checkout theo thời gian, có vạch SLO; CPU từng service theo thời gian. Dùng `mermaid xychart` để GitHub tự vẽ, không thêm công cụ vẽ. Nếu `xychart` không đủ (ví dụ nhiều đường trên một biểu đồ), người làm chọn cách khác và ghi lý do.
6. **Độ đúng**: kết quả từng kiểm tra.
7. **Ba lần chạy**: con số của từng lần và trung vị.

**"Ứng viên chỗ nghẽn"** do script đề xuất bằng một luật đơn giản, ví dụ service đầu tiên có CPU sát limit hoặc throttling, pool có người chờ, hay lag tăng liên tục. Đó chỉ là đề xuất. Kết luận chỗ nghẽn do người viết journal đưa ra, kèm bằng chứng (trace, dashboard), theo phản mục tiêu ở mục 2.

### 9.3 Report tổng hợp

Một trang `docs/benchmarks/README.md` liệt kê các lần chạy và trả lời hai câu hỏi ở mục 1 bằng trung vị của lớp 1 và lớp 2. README của repo dẫn tới trang này, kèm một ảnh dashboard "Hệ thống" khi S1 đang chạy và một ảnh khi S2 làm HPA scale.

## 10. Tiêu chí hoàn thành

**8a (phần monitor)**

1. Trên k3d, dashboard "Hệ thống" có dữ liệu cho mọi service; một script (như `check-dashboards.sh`) xác nhận mọi truy vấn trên các dashboard đều trả dữ liệu.
2. Xoá một pod hay làm một pod bị OOM kill thì dashboard hiện sự kiện đó trong khoảng 30 s.
3. RAM thật của phần monitor được đo và ghi trong journal.

**8b**

4. Một lệnh chạy S1 hoặc S2 ở lớp chọn được, từ lúc chờ máy rảnh tới lúc có report.
5. S1 và S2 có report cho cả hai lớp, mỗi report 3 lần chạy, kiểm tra độ đúng đều đạt.
6. `docs/benchmarks/README.md` trả lời hai câu hỏi ở mục 1 kèm điều kiện; chỗ nghẽn có kết luận kèm bằng chứng trong journal, hoặc ghi "chưa xác định được".
7. HPA scale Inventory trong S2 (đã phóng to, 8.2), thấy được trên dashboard và trong report (tiêu chí của lộ trình cũ).
8. Cập nhật mục 7 và 9 của thiết kế tổng, README, `docs/guides/` (cách chạy benchmark).

## 11. Để lại cho người làm

- Collector trong LGTM tự scrape `kube-state-metrics` và kubelet, hay thêm một collector riêng.
- k6 ghi vào Prometheus bằng remote write hay bằng OTLP (sau khi kiểm chứng, 9.1).
- Cách đưa state về ban đầu giữa hai lần chạy: cài lại release và xoá volume, hay truncate và seed lại, miễn là nhanh và lặp lại được.
- Bước nhảy VU, độ dài bậc, mức bắt đầu: chọn sau một lần chạy dò, ghi vào report.
- Luật cụ thể của "ứng viên chỗ nghẽn".
- Tên file report và cấu trúc số thô.
- Những service được bật HPA ở lớp 2 (ngoài Inventory), dựa trên kết quả lớp 1.

## 12. Giới hạn chấp nhận trước

- Con số chỉ đúng trên máy này và với tỉ lệ hành vi đã chọn. Đổi tỉ lệ thì đổi con số.
- Máy bắn tải chạy chung máy nên lấy một phần CPU của hệ thống được đo.
- Đăng nhập không được đo.
- Hạ tầng dùng chung (PostgreSQL một container, Kafka, Redis, Keycloak) không được scale; nếu chúng là chỗ nghẽn thì report nói vậy, không sửa trong giai đoạn này.
