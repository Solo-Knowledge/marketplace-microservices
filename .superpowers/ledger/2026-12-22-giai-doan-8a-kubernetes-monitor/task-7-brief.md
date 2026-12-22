### Task 7: Values cho benchmark, HPA và số đo RAM

**Files:**
- Create: `deploy/helm/marketplace/values-bench-example.yaml`

**Interfaces:**
- Produces: một file values mẫu để 8b nhân bản. Nó đổi `resources` của `inventory` (thêm `limits.cpu: "1"`), bật `hpa` cho `inventory`, và đặt `replicas: 2` cho `catalog`. Không sửa template.

- [ ] **Step 1: Áp file mẫu.** `helm upgrade marketplace deploy/helm/marketplace -n marketplace --reuse-values -f deploy/helm/marketplace/values-bench-example.yaml --wait`.
- [ ] **Step 2: Kiểm tra.**
  - `kubectl -n marketplace get hpa inventory -o jsonpath='{.status.currentMetrics[0].resource.current.averageUtilization}'` cho một số (không rỗng, không `<unknown>`); chờ tối đa 60 s, vì metrics-server cần một chu kỳ.
  - `kubectl -n marketplace get deploy catalog -o jsonpath='{.status.readyReplicas}'` → `2`.
  - Panel "HPA" của dashboard "Hệ thống" có dữ liệu.
- [ ] **Step 3: Trả về mặc định.** `helm rollback`, rồi chạy lại `STACK=k3d bash scripts/smoke.sh`. Kỳ vọng: `SMOKE OK`.
- [ ] **Step 4: Đo.** Ghi số đo vào `docs/journal/phase-8-kubernetes-and-benchmark.md` (tạo mới, theo khuôn của journal giai đoạn 7), kèm `nproc`, `free -g`, load và nơi đo.
  - RAM: `kubectl top pods -A` và `docker stats --no-stream k3d-marketplace-server-0` sau `smoke.sh`, gồm tổng của cluster, tổng phần monitor (namespace `monitoring`), và từng pod.
  - Thời gian `k3d-up.sh` lần đầu (cluster mới, cache Maven đã có) và lần chạy lại không đổi code.
- [ ] **Step 5: Commit** `feat(k8s): sample benchmark values and the measured memory budget`.

