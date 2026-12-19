# Task 1 report (steps 4-7)

Added TraceContextsTests (12 cases incl. `a-b-c-d`), four OutboxTests (traced row, untraced row, not-acknowledged exports no span, metrics) and one ConsumerTests case (dead-letter counter +1). pom: test deps spring-boot-micrometer-tracing-test and opentelemetry-sdk-testing. TracingConfiguration comment corrected.

Test run: `./mvnw -B -pl common test` -> 37 tests, 0 failures (TraceContexts 12, Consumer 7, Outbox 11, others 7).

TDD notes: the new tests passed against the drafted code with no production fixes needed. Only red seen: TraceContextsTests failed first on missing DataSource (test app needed excludes) and then on `current()==null` because spans are only recorded with `@AutoConfigureTracing` (added to the test class). Probe showed a Tracer bean (OtelTracer) exists without it, so the old comment was partly right; the comment now says it records spans only with @AutoConfigureTracing.

Concerns: OutboxTests now takes ~140 s. Maven prints "Surefire is going to kill self fork JVM" after the run (exit still success).
