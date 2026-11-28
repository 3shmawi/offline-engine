# Evidence records

One file per real-device test run: `evidence/<stage>/<YYYY-MM-DD>-<test-id>.md` (test IDs T1–T14 are defined in `docs/assessment.md`).

## Template

```markdown
# <test-id> — <short title>

- Date / location / weather:
- Tester(s):
- Transport and build (commit SHA):
- Devices (model, OS version, role host/member):
- Headset(s):
- Screen state / app state (foreground, background, locked):
- Distance and line of sight:
- Duration:
- Metrics CSV: evidence/<stage>/data/<file>.csv

## Result

PASS / FAIL against the criteria in docs/assessment.md, with the numbers
(p50/p95 latency, loss %, jitter, reconnect times, battery %/h).

## Notes

Anomalies, crashes, OS prompts, anything surprising.
```
