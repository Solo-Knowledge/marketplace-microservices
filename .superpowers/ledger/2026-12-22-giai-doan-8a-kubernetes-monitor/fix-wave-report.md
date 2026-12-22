# Fix wave report
Done: items 1-9. Item 1: compose stop now uses --profile observability --profile chaos (README, troubleshooting, k3d-up.sh message). Item 4: lib.sh prepends ~/.local/bin to PATH (one line); README says so. Item 8: k3d_upgrade got --timeout 15m; --kube-context skipped (about 15 kubectl/helm calls in lib.sh, not a small change).
Checks: check-chart-env OK (11 apps); shellcheck lib.sh clean; WalletApiTests 19 run, 0 failures.
