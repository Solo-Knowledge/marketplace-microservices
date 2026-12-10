# Thử runner Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development to implement this plan task-by-task.

**Goal:** Thử runner chạy plan trên GitHub Actions bằng một script chào nhỏ.

**Architecture:** Một script bash `greet.sh` và một test bash cho nó, tách thành hai task.

**Tech Stack:** bash

**Spec:** không có — plan mẫu chỉ dùng để thử runner

---

### Task 1: Script chào mặc định

**Files:**
- Create: `scripts/plan-run/smoke/greet.sh`
- Create: `scripts/plan-run/smoke/greet-test.sh`

- [ ] **Step 1: Viết test.** `greet-test.sh` chạy `greet.sh` không đối số và kiểm tra đầu ra đúng bằng `Xin chào, thế giới`. Test trả mã khác 0 nếu sai.
- [ ] **Step 2: Chạy test, mong đợi FAIL** vì `greet.sh` chưa có.
- [ ] **Step 3: Viết `greet.sh`.** Bắt đầu bằng `set -euo pipefail`, in `Xin chào, thế giới`.
- [ ] **Step 4: Chạy `bash scripts/plan-run/smoke/greet-test.sh`, mong đợi PASS.**
- [ ] **Step 5: Commit:** `feat(smoke): add greet script`

### Task 2: Chào theo tên

**Files:**
- Modify: `scripts/plan-run/smoke/greet.sh`
- Modify: `scripts/plan-run/smoke/greet-test.sh`

- [ ] **Step 1: Thêm test.** `greet.sh An` phải in `Xin chào, An`; trường hợp không đối số vẫn in `Xin chào, thế giới`.
- [ ] **Step 2: Chạy test, mong đợi FAIL** ở trường hợp có tên.
- [ ] **Step 3: Sửa `greet.sh`** để nhận `NAME` tuỳ chọn và in `Xin chào, NAME`.
- [ ] **Step 4: Chạy `bash scripts/plan-run/smoke/greet-test.sh`, mong đợi PASS.**
- [ ] **Step 5: Commit:** `feat(smoke): greet by name`
