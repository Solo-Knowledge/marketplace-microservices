### Task 3: `STACK` trong `lib.sh`, và `smoke.sh` trên k3d

**Files:**
- Modify: `scripts/lib.sh`, `scripts/smoke.sh`
- Modify (chỉ thêm `require_compose` ngay sau `source lib.sh`): `k1-payment-retry.sh`, `k2-flash-sale.sh`, `k3-duplicate-checkout.sh`, `k5-slow-inventory.sh`, `demo-outage-recovery.sh`, `demo-payment-timeout.sh`, `measure-order-search.sh`, `pending-to-reserved.sh`, `rebuild-order-query.sh`

**Interfaces:**
- Produces (trong `lib.sh`; `STACK="${STACK:-compose}"`, giá trị khác `compose` hay `k3d` thì `fail`):
  - `on_k3d`: thành công khi `STACK=k3d`.
  - `require_compose`: trên k3d thì `fail "$(basename "$0") runs on Compose only (STACK=k3d is not supported)"`.
  - `sql DATABASE QUERY`: giữ chữ ký cũ. Trên k3d là `kubectl -n marketplace exec -i postgres-0 -- psql -U "$1" -d "$1" -tA -c "$2"`.
  - `kafka_cli TOOL ARGS...`: chạy `$KAFKA_BIN/<TOOL>` trong container Kafka (`docker compose exec -T kafka` hoặc `kubectl exec -i kafka-0`).
  - `stack_stop SERVICE...`, `stack_start SERVICE...`, `stack_kill SERVICE`.
    - Compose: `stop`, `start`, `kill`.
    - k3d, `stack_stop`: ghi số replica hiện tại vào mảng `STOPPED_REPLICAS[svc]`, scale về 0, rồi `kubectl wait --for=delete pod -l app.kubernetes.io/name=<svc>`.
    - k3d, `stack_start`: scale về số đã ghi (mặc định 1), rồi `kubectl rollout status`.
    - k3d, `stack_kill`: `kubectl delete pod -l … --wait=false`.
    - Trên k3d, `stack_stop` fail nếu service có HPA: `"<svc> has an HPA; turn it off before this script"`.
  - `k3d_upgrade HELM_ARGS...`: lần gọi đầu ghi `helm history` revision hiện tại vào `K3D_BASE_REVISION`. Sau đó chạy `helm upgrade marketplace deploy/helm/marketplace -n marketplace --reuse-values --wait <args>`.
  - `k3d_restore`: nếu có `K3D_BASE_REVISION` thì `helm rollback marketplace "$K3D_BASE_REVISION" --wait`. Sau đó trả các service còn trong `STOPPED_REPLICAS`.
  - `total_lag`, `offsets`, `debits_of`, `trace_id_of` đổi sang `kafka_cli` và `sql`, không đổi chữ ký.

- [ ] **Step 1: Ghi kết quả Compose làm mốc.** Trên Compose (stack đang chạy, `STACK` không đặt), chạy `bash scripts/smoke.sh`. Kỳ vọng: `SMOKE OK` (dùng để so sau khi sửa).
- [ ] **Step 2: Sửa `lib.sh` theo Interfaces.** Mọi chỗ `docker compose exec` trong `lib.sh` đi qua `sql` hoặc `kafka_cli`. `smoke.sh` không gọi `docker compose` (đã kiểm tra), nên chỉ cần chạy được với lib mới.
- [ ] **Step 3: Thêm `require_compose`** vào chín script trong danh sách Files.
- [ ] **Step 4: Kiểm tra.**
  - `STACK=k3d bash scripts/k2-flash-sale.sh; echo $?`. Kỳ vọng: dòng `k2-flash-sale.sh runs on Compose only…`, mã `1`, và không có dòng nào của `docker compose`.
  - `STACK=foo bash scripts/smoke.sh`. Kỳ vọng: thoát 1.
  - `shellcheck` (image `koalaman/shellcheck:v0.12.0`) sạch trên `lib.sh`.
- [ ] **Step 5: Chạy smoke trên cả hai nền.** Trên k3d (`docker compose stop` trước, rồi `scripts/k3d-up.sh`), chạy `STACK=k3d bash scripts/smoke.sh`. Kỳ vọng: `SMOKE OK` (đơn tới `DELIVERED`, email tới Mailpit). Sau đó `k3d-down.sh`, `docker compose start`, chạy `bash scripts/smoke.sh`. Kỳ vọng: `SMOKE OK`.
- [ ] **Step 6: Chạy lại `k3d-up.sh` trên cluster đã có dữ liệu.**
  - Trên k3d sau smoke, ghi `n1=$(STACK=k3d bash -c 'source scripts/lib.sh; sql catalog "SELECT count(*) FROM shops"')`.
  - Thêm một dòng comment vào một file Java bất kỳ (chưa commit), chạy `scripts/k3d-up.sh`.
  - Kỳ vọng: tag image có `-dirty-`; `helm history marketplace -n marketplace` thêm một revision; pod `catalog` mới chạy image có tag đó; đếm lại số shop vẫn bằng `n1`.
  - Bỏ dòng comment.
- [ ] **Step 7: Commit** `feat(scripts): pick Compose or k3d with STACK`.

