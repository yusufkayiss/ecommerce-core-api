#!/usr/bin/env bash
set -euo pipefail

BASE_URL="${BASE_URL:-http://localhost:8080}"
CORE_URL="${CORE_URL:-http://localhost:8081}"
POSTGRES_CONTAINER="${POSTGRES_CONTAINER:-ecommerce-postgres}"
GATEWAY_CONTAINER="${GATEWAY_CONTAINER:-api-gateway}"
GATEWAY_MGMT_PORT="${GATEWAY_MGMT_PORT:-8084}"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
CREDS_FILE="${SCRIPT_DIR}/.demo-admin.env"

HAS_JQ=0
if command -v jq >/dev/null 2>&1; then
  HAS_JQ=1
fi

PYTHON_CMD=""
if command -v python3 >/dev/null 2>&1 && python3 -c "import json" >/dev/null 2>&1; then
  PYTHON_CMD="python3"
elif command -v python >/dev/null 2>&1 && python -c "import json" >/dev/null 2>&1; then
  PYTHON_CMD="python"
fi

info() { printf '[INFO] %s\n' "$*"; }
ok()   { printf '[OK]   %s\n' "$*"; }
fail() { printf '[FAIL] %s\n' "$*" >&2; exit 1; }

HTTP_STATUS=""
HTTP_BODY=""

http_req() {
  local method="$1"
  local url="$2"
  local data="${3:-}"
  local token="${4:-}"
  local raw

  local args=(-sS -w $'\n%{http_code}' -X "$method" "$url" -H "Accept: application/json")
  if [[ -n "$token" ]]; then
    args+=(-H "Authorization: Bearer ${token}")
  fi
  if [[ -n "$data" ]]; then
    args+=(-H "Content-Type: application/json" -d "$data")
  fi

  raw="$(curl "${args[@]}")"
  HTTP_STATUS="${raw##*$'\n'}"
  HTTP_BODY="${raw%$'\n'*}"
}

wait_for_health() {
  local url="$1"
  local label="$2"
  local timeout="${3:-90}"
  local elapsed=0

  info "Waiting for ${label} (${url})..."
  while (( elapsed < timeout )); do
    if curl -fsS --max-time 3 "$url" >/dev/null 2>&1; then
      ok "${label} is up."
      return 0
    fi
    sleep 2
    elapsed=$((elapsed + 2))
  done
  fail "${label} did not become ready within ${timeout}s."
}

wait_for_gateway_health() {
  local label="$1"
  local timeout="${2:-90}"
  local elapsed=0

  info "Waiting for ${label} (internal port ${GATEWAY_MGMT_PORT}/actuator/health)..."
  while (( elapsed < timeout )); do
    if [[ -n "${GATEWAY_HEALTH_URL:-}" ]]; then
      curl -fsS --max-time 3 "$GATEWAY_HEALTH_URL" >/dev/null 2>&1 && { ok "${label} is up."; return 0; }
    elif docker exec "$GATEWAY_CONTAINER" sh -c "if command -v curl >/dev/null 2>&1; then curl -fsS --max-time 3 http://127.0.0.1:${GATEWAY_MGMT_PORT}/actuator/health; else wget -qO- -T 3 http://127.0.0.1:${GATEWAY_MGMT_PORT}/actuator/health; fi" >/dev/null 2>&1; then
      ok "${label} is up."
      return 0
    fi
    sleep 2
    elapsed=$((elapsed + 2))
  done
  fail "${label} did not become ready within ${timeout}s."
}

json_get_string() {
  local json="$1"
  local key="$2"
  if [[ "$HAS_JQ" -eq 1 ]]; then
    printf '%s' "$json" | jq -r --arg k "$key" '.[$k] // empty'
  elif [[ -n "$PYTHON_CMD" ]]; then
    printf '%s' "$json" | "$PYTHON_CMD" -c 'import json,sys; d=json.load(sys.stdin); v=d.get(sys.argv[1]); print("" if v is None else v)' "$key"
  else
    printf '%s' "$json" | grep -oE "\"${key}\"[[:space:]]*:[[:space:]]*\"[^\"]*\"" | head -n1 | sed -E "s/.*:[[:space:]]*\"([^\"]*)\"/\1/" || true
  fi
}

json_get_id_by_field() {
  local json="$1"
  local match_key="$2"
  local match_val="$3"
  if [[ "$HAS_JQ" -eq 1 ]]; then
    printf '%s' "$json" | jq -r --arg k "$match_key" --arg v "$match_val" '.[] | select(.[$k] == $v) | .id' | head -n1
  elif [[ -n "$PYTHON_CMD" ]]; then
    printf '%s' "$json" | "$PYTHON_CMD" -c 'import json,sys; data=json.load(sys.stdin); print(next((str(x["id"]) for x in data if x.get(sys.argv[1])==sys.argv[2]), ""))' "$match_key" "$match_val"
  else
    printf '%s' "$json" | tr '{' '\n' | grep -E "\"${match_key}\"[[:space:]]*:[[:space:]]*\"${match_val}\"" | grep -oE '"id"[[:space:]]*:[[:space:]]*[0-9]+' | head -n1 | grep -oE '[0-9]+' || true
  fi
}

json_get_id() {
  local json="$1"
  if [[ "$HAS_JQ" -eq 1 ]]; then
    printf '%s' "$json" | jq -r '.id // empty'
  elif [[ -n "$PYTHON_CMD" ]]; then
    printf '%s' "$json" | "$PYTHON_CMD" -c 'import json,sys; d=json.load(sys.stdin); v=d.get("id"); print("" if v is None else v)'
  else
    printf '%s' "$json" | grep -oE '"id"[[:space:]]*:[[:space:]]*[0-9]+' | head -n1 | grep -oE '[0-9]+' || true
  fi
}

load_or_create_admin_creds() {
  if [[ -f "$CREDS_FILE" ]]; then
    # shellcheck disable=SC1090
    source "$CREDS_FILE"
  fi

  if [[ -z "${DEMO_ADMIN_EMAIL:-}" || -z "${DEMO_ADMIN_PASSWORD:-}" ]]; then
    DEMO_ADMIN_EMAIL="${DEMO_ADMIN_EMAIL:-admin.demo@ecommerce.local}"
    local rand_hex
    if command -v openssl >/dev/null 2>&1; then
      rand_hex="$(openssl rand -hex 12)"
    else
      rand_hex="$(LC_ALL=C tr -dc 'a-f0-9' </dev/urandom | head -c 24)"
    fi
    DEMO_ADMIN_PASSWORD="Demo!${rand_hex}"

    (
      umask 077
      cat > "$CREDS_FILE" <<EOF
DEMO_ADMIN_EMAIL=${DEMO_ADMIN_EMAIL}
DEMO_ADMIN_PASSWORD=${DEMO_ADMIN_PASSWORD}
EOF
    )
    ok "Generated demo admin credentials at scripts/.demo-admin.env (gitignored)."
  else
    info "Reusing demo admin credentials from scripts/.demo-admin.env."
  fi
}

ensure_category() {
  local token="$1"
  local name="$2"
  local description="$3"

  http_req "GET" "${BASE_URL}/api/v1/categories" "" "$token"
  if [[ "$HTTP_STATUS" != "200" ]]; then
    fail "GET /api/v1/categories failed (HTTP ${HTTP_STATUS}): ${HTTP_BODY}"
  fi

  local existing_id
  existing_id="$(json_get_id_by_field "$HTTP_BODY" "name" "$name")"
  if [[ -n "$existing_id" ]]; then
    ok "Category '${name}' already exists (id=${existing_id})." >&2
    printf '%s' "$existing_id"
    return 0
  fi

  local payload
  payload="$(printf '{"name":"%s","description":"%s","parentId":null}' "$name" "$description")"
  http_req "POST" "${BASE_URL}/api/v1/categories" "$payload" "$token"
  if [[ "$HTTP_STATUS" != "200" && "$HTTP_STATUS" != "201" ]]; then
    fail "POST /api/v1/categories failed for '${name}' (HTTP ${HTTP_STATUS}): ${HTTP_BODY}"
  fi

  local new_id
  new_id="$(json_get_id "$HTTP_BODY")"
  [[ -n "$new_id" ]] || fail "Could not parse category id from response: ${HTTP_BODY}"
  ok "Created category '${name}' (id=${new_id})." >&2
  printf '%s' "$new_id"
}

ensure_product() {
  local token="$1"
  local sku="$2"
  local name="$3"
  local description="$4"
  local price="$5"
  local stock="$6"
  local category_id="$7"

  http_req "GET" "${BASE_URL}/api/v1/products" "" "$token"
  if [[ "$HTTP_STATUS" != "200" ]]; then
    fail "GET /api/v1/products failed (HTTP ${HTTP_STATUS}): ${HTTP_BODY}"
  fi

  local existing_id
  existing_id="$(json_get_id_by_field "$HTTP_BODY" "sku" "$sku")"
  if [[ -n "$existing_id" ]]; then
    ok "Product '${sku}' already exists (id=${existing_id})."
    return 0
  fi

  local payload
  payload="$(printf '{"name":"%s","description":"%s","price":%s,"stockQuantity":%s,"sku":"%s","categoryId":%s}' \
    "$name" "$description" "$price" "$stock" "$sku" "$category_id")"
  http_req "POST" "${BASE_URL}/api/v1/products" "$payload" "$token"
  if [[ "$HTTP_STATUS" != "200" && "$HTTP_STATUS" != "201" ]]; then
    fail "POST /api/v1/products failed for '${sku}' (HTTP ${HTTP_STATUS}): ${HTTP_BODY}"
  fi

  local new_id
  new_id="$(json_get_id "$HTTP_BODY")"
  ok "Created product '${sku}' — ${name} (id=${new_id})."
}

main() {
  command -v curl >/dev/null 2>&1 || fail "curl is required."
  command -v docker >/dev/null 2>&1 || fail "docker is required."

  wait_for_health "${CORE_URL}/actuator/health" "ecommerce-api" 90
  wait_for_gateway_health "api-gateway" 90

  load_or_create_admin_creds

  # 1) Register demo admin (ignore if already registered)
  local reg_payload
  reg_payload="$(printf '{"firstName":"Demo","lastName":"Admin","email":"%s","password":"%s"}' \
    "$DEMO_ADMIN_EMAIL" "$DEMO_ADMIN_PASSWORD")"
  http_req "POST" "${BASE_URL}/api/v1/auth/register" "$reg_payload"
  if [[ "$HTTP_STATUS" == "200" || "$HTTP_STATUS" == "201" ]]; then
    ok "Registered demo admin user (${DEMO_ADMIN_EMAIL})."
  elif [[ "$HTTP_STATUS" == "400" || "$HTTP_STATUS" == "409" ]]; then
    info "Demo admin user already exists (${DEMO_ADMIN_EMAIL}); continuing."
  else
    fail "POST /api/v1/auth/register failed (HTTP ${HTTP_STATUS}): ${HTTP_BODY}"
  fi

  # 2) Promote to ADMIN in PostgreSQL (safe psql variable binding)
  local role_result
  role_result="$(docker exec -i "$POSTGRES_CONTAINER" \
    sh -c 'psql -qtA -U "$POSTGRES_USER" -d "$POSTGRES_DB" -v ON_ERROR_STOP=1 -v admin_email="$1"' \
    _ "$DEMO_ADMIN_EMAIL" <<'SQL'
UPDATE users SET role = 'ADMIN' WHERE email = :'admin_email' RETURNING role;
SQL
  )"
  role_result="$(printf '%s' "$role_result" | tr -d '\r[:space:]')"
  if [[ "$role_result" != "ADMIN" ]]; then
    fail "Failed to promote ${DEMO_ADMIN_EMAIL} to ADMIN in ${POSTGRES_CONTAINER} (got: '${role_result}')."
  fi
  ok "Confirmed ADMIN role for ${DEMO_ADMIN_EMAIL}."

  # 3) Authenticate to get fresh ROLE_ADMIN JWT
  local auth_payload
  auth_payload="$(printf '{"email":"%s","password":"%s"}' "$DEMO_ADMIN_EMAIL" "$DEMO_ADMIN_PASSWORD")"
  http_req "POST" "${BASE_URL}/api/v1/auth/authenticate" "$auth_payload"
  if [[ "$HTTP_STATUS" != "200" ]]; then
    fail "Admin login failed (HTTP ${HTTP_STATUS}): ${HTTP_BODY}"
  fi

  local admin_token
  admin_token="$(json_get_string "$HTTP_BODY" "token")"
  [[ -n "$admin_token" ]] || fail "Admin token missing in response: ${HTTP_BODY}"
  ok "Authenticated as ADMIN."

  # 4) Seed categories & products
  local electronics_id accessories_id
  electronics_id="$(ensure_category "$admin_token" "Electronics" "Demo audio, keyboards, and computing gear")"
  accessories_id="$(ensure_category "$admin_token" "Accessories" "Demo desk accessories and cables")"

  ensure_product "$admin_token" "DEMO-HP-001" "DEMO Wireless Headphones" "Noise-cancelling wireless headphones" "149.99" "50" "$electronics_id"
  ensure_product "$admin_token" "DEMO-KB-001" "DEMO Mechanical Keyboard" "Compact tactile mechanical keyboard" "89.99" "40" "$electronics_id"
  ensure_product "$admin_token" "DEMO-MS-001" "DEMO Ergonomic Mouse" "Wireless ergonomic vertical mouse" "59.99" "60" "$accessories_id"
  ensure_product "$admin_token" "DEMO-CB-001" "DEMO USB-C Cable" "2m braided fast-charging USB-C cable" "19.99" "100" "$accessories_id"

  # 5) Reindex Elasticsearch
  http_req "POST" "${BASE_URL}/api/v1/products/reindex" "" "$admin_token"
  if [[ "$HTTP_STATUS" != "200" && "$HTTP_STATUS" != "202" && "$HTTP_STATUS" != "204" ]]; then
    fail "POST /api/v1/products/reindex failed (HTTP ${HTTP_STATUS}): ${HTTP_BODY}"
  fi
  ok "Triggered Elasticsearch product reindex (HTTP ${HTTP_STATUS})."

  printf '\nSeed complete. Next: bash scripts/smoke-test.sh\n'
}

main "$@"