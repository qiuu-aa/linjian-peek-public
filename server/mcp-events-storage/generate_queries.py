"""Generate the exact SQL allowlist used by the narrowly scoped storage Worker."""
import ast
import json
import sys
from pathlib import Path

root = Path(__file__).resolve().parents[1]
tree = ast.parse("\n".join((root / name).read_text() for name in ("mcp_events.py", "chat_doorbell.py")))
target = Path(__file__).with_name("queries.json")
# Retain previous queries for rolling deploys and rollback of the existing phone path.
queries = set(json.loads(target.read_text()))
for node in ast.walk(tree):
    if isinstance(node, ast.Constant) and isinstance(node.value, str):
        sql = node.value.strip()
        if sql.startswith(("SELECT ", "UPDATE ", "INSERT ", "PRAGMA ", "DELETE ", "CREATE ")):
            queries.add(" ".join(sql.split()))
for migration in sorted((root / "migrations").glob("*.sql")):
    for sql in migration.read_text().split(";"):
        if sql.strip():
            queries.add(" ".join(sql.split()))
for name in ("source_transport", "device_id", "payload_json"):
    queries.add(f"ALTER TABLE doorbell_events ADD COLUMN {name} TEXT")
if "--check" in sys.argv:
    if queries != set(json.loads(target.read_text())):
        raise SystemExit("Storage query manifest is stale; run generate_queries.py")
else:
    target.write_text(json.dumps(sorted(queries), ensure_ascii=False, indent=2) + "\n")
