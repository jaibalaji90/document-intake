#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."
project="intake-smoke-$$"
scratch="$(mktemp -d)"
export INTAKE_PORT="${INTAKE_SMOKE_PORT:-18080}"
base_url="http://127.0.0.1:${INTAKE_PORT}"

compose() {
  docker compose -p "$project" "$@"
}

cleanup() {
  local result=$?
  if (( result != 0 )); then
    compose logs --no-color || true
  fi
  compose down -v || true
  rm -rf "$scratch"
}
trap cleanup EXIT

# Create a job while only the API and database are running.
compose up -d --build api
for (( attempt=0; attempt<60; attempt++ )); do
  if curl -fs --max-time 2 "$base_url/actuator/health" >/dev/null; then
    break
  fi
  sleep 1
done
curl -fsS --max-time 3 "$base_url/actuator/health"
printf '\n'

post() {
  curl -sS --max-time 5 -o "$scratch/$1.json" -w '%{http_code}' \
    -H 'Content-Type: text/plain; charset=UTF-8' \
    -H 'Idempotency-Key: smoke-test' --data-binary "$2" "$base_url/api/jobs"
}
source_text=$'hello world\nagain'
test "$(post first "$source_text")" = 202
test "$(post replay "$source_text")" = 200
test "$(post conflict 'different document')" = 409

job_id="$(python3 - "$scratch" <<'PY'
import json
import pathlib
import sys

root = pathlib.Path(sys.argv[1])
first = json.loads((root / "first.json").read_text())
replay = json.loads((root / "replay.json").read_text())
assert first["id"] == replay["id"]
assert first["status"] == replay["status"] == "QUEUED"
print(first["id"])
PY
)"
compose up -d --scale worker=2 worker

python3 - "$base_url/api/jobs/$job_id" <<'PY'
import json
import sys
import time
from urllib.request import urlopen

for _ in range(60):
    with urlopen(sys.argv[1], timeout=3) as response:
        job = json.load(response)
    if job["status"] == "COMPLETED":
        assert (job["lineCount"], job["wordCount"], job["byteCount"]) == (2, 3, 17)
        print(f"PASS: queued job {job['id']} completed after workers started")
        break
    time.sleep(1)
else:
    raise SystemExit("Job did not reach COMPLETED")
PY
