# Kết quả benchmark

Sinh bởi `scripts/bench/benchctl.py summary` từ các report trong thư mục này. Mọi con số là trung vị của các lần chạy trong một report, chỉ đúng trên máy và với điều kiện ghi kèm.

Chưa có lần đo nào. Một lần đo (trên k3d, máy rảnh; profile `full` cần cây làm việc sạch):

```bash
STACK=k3d bash scripts/bench/bench.sh s1 layer1 --profile full --runs 3
```

Report và số thô ghi vào thư mục này; chạy lại `python3 scripts/bench/benchctl.py summary --dir docs/benchmarks --out docs/benchmarks/README.md` để cập nhật trang này. Chi tiết: mục "Benchmark" của README ở gốc repo.
