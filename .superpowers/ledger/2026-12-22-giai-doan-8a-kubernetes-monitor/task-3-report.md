# Task 3 report
- lib.sh: STACK (compose|k3d, else fail), on_k3d, require_compose, sql/kafka_cli routed per stack, stack_stop/start/kill, k3d_upgrade/k3d_restore (helm rollback/upgrade pass -n marketplace), total_lag/offsets/debits_of/trace_id_of via kafka_cli/sql. chaos_up/observability_up still Compose-only (not in brief).
- require_compose added to the nine scripts.
- Verified: Compose baseline SMOKE OK (before edits); STACK=k3d k2 -> message, exit 1; STACK=foo smoke -> exit 1; shellcheck v0.12.0 clean (-s bash); k3d smoke SMOKE OK; step 6: n1=4 shops before and after, tag a33cf0bfe2ef-dirty-3b345716 -> -dirty-9d8f72b5, helm revision 2, catalog pod on new tag; stack_stop/k3d_restore tried on shipping; Compose smoke after: SMOKE OK. Comment edit reverted.
- Concern: first k3d smoke run FAILED at flash sale (503 from gateway) because order was OOMKilled (384Mi limit, telemetry on by default). Rerun passed; inventory also had 1 restart; order ~370Mi/384Mi at rest after smoke. App memory limits are tight on k3d with telemetry on.
- Note: k3d-up tag is always -dirty- while scripts are uncommitted.
