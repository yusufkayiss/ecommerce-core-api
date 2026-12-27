#!/usr/bin/env bash
set -euo pipefail

BASE_URL="${BASE_URL:-http://localhost:8080}"
CORE_URL="${CORE_URL:-http://localhost:8081}"
NOTIF_URL="${NOTIF_URL:-http://localhost:8082}"
PAY_URL="${PAY_URL:-http://localhost:8083}"
GATEWAY_CONTAINER="${GATEWAY_CONTAINER:-api-gateway}"
GATEWAY_MGMT_PORT="${GATEWAY_MGMT_PORT:-8084}"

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

PASSED=0
pass() { PASSED=$((PASSED + 1)); printf '[PASS] %s\n' "$*"; }
warn() { printf '[WARN] %s\n' "$*"; }
fail() { printf '[FAIL] %s\n' "$*" >&2; exit 1; }

HTTP_STATUS=""
HTTP_BODY=""

http_req() {
  local method="$1"
  local url="$2"
  local data="${3:-}"
  local token="${4:-}"
  local idempotency_key="${5:-}"
  local raw

  local args=(-sS -w $'\n%{http_code}' -X "$method" "$url" -H "Accept: application/json")
  if [[ -n "$token" ]]; then
    args+=(-H "Authorization: Bearer ${token}")
  fi
  if [[ -n "$idempotency_key" ]]; then
    args+=(-H "Idempotency-Key: ${idempotency_key}")
  fi
  if [[ -n "$data" ]]; then
    args+=(-H "Content-Type: application/json" -d "$data")
  fi

  raw="$(curl "${args[@]}")"
  HTTP_STATUS="${raw##*$'\n'}"
  HTTP_BODY="${raw%$'\n'*}"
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

json_get_num() {
  local json="$1"
  local key="$2"
  if [[ "$HAS_JQ" -eq 1 ]]; then
    printf '%s' "$json" | jq -r --arg k "$key" '.[$k] // empty'
  elif [[ -n "$PYTHON_CMD" ]]; then
    printf '%s' "$json" | "$PYTHON_CMD" -c 'import json,sys; d=json.load(sys.stdin); v=d.get(sys.argv[1]); print("" if v is None else v)' "$key"
  else
    printf '%s' "$json" | grep -oE "\"${key}\"[[:space:]]*:[[:space:]]*[0-9]+" | head -n1 | grep -oE '[0-9]+' || true
  fi
}

pick_in_stock_product_id() {
  local json="$1"
  if [[ "$HAS_JQ" -eq 1 ]]; then
    printf '%s' "$json" | jq -r '(if type=="object" then (.content // []) else . end) | map(select((.stockQuantity // 0) > 0)) | .[0].id // empty'
  elif [[ -n "$PYTHON_CMD" ]]; then
    printf '%s' "$json" | "$PYTHON_CMD" -c 'import json,sys; d=json.load(sys.stdin); items=d.get("content",[]) if isinstance(d,dict) else d; print(next((str(x["id"]) for x in items if (x.get("stockQuantity") or 0) > 0), ""))'
  else
    printf '%s' "$json" | tr '{' '\n' | grep -E '"stockQuantity"[[:space:]]*:[[:space:]]*[1-9][0-9]*' | grep -oE '"id"[[:space:]]*:[[:space:]]*[0-9]+' | head -n1 | grep -oE '[0-9]+' || true
  fi
}

main() {
  command -v curl >/dev/null 2>&1 || fail "curl is required."

  # 1) Health checks across all 4 Spring Boot services
  local svc url
  local gw_health=""
  if [[ -n "${GATEWAY_HEALTH_URL:-}" ]]; then
    http_req "GET" "$GATEWAY_HEALTH_URL"
    [[ "$HTTP_STATUS" == "200" ]] || fail "Health check api-gateway failed (HTTP ${HTTP_STATUS}): ${HTTP_BODY}"
    pass "Health check api-gateway (HTTP 200)"
  else
    gw_health="$(docker exec "$GATEWAY_CONTAINER" sh -c "if command -v curl >/dev/null 2>&1; then curl -fsS --max-time 3 http://127.0.0.1:${GATEWAY_MGMT_PORT}/actuator/health; else wget -qO- -T 3 http://127.0.0.1:${GATEWAY_MGMT_PORT}/actuator/health; fi" 2>&1)" \
      || fail "Health check api-gateway failed on internal port ${GATEWAY_MGMT_PORT}: ${gw_health}"
    if printf '%s' "$gw_health" | grep -q '"status"[[:space:]]*:[[:space:]]*"UP"'; then
      pass "Health check api-gateway (internal :${GATEWAY_MGMT_PORT}, UP)"
    else
      fail "Health check api-gateway returned unexpected body: ${gw_health}"
    fi
  fi

  for pair in \
    "ecommerce-api:${CORE_URL}/actuator/health" \
    "notification-service:${NOTIF_URL}/actuator/health" \
    "payment-service:${PAY_URL}/actuator/health"; do
    svc="${pair%%:*}"
    url="${pair#*:}"
    http_req "GET" "$url"
    if [[ "$HTTP_STATUS" == "200" ]]; then
      pass "Health check ${svc} (HTTP 200)"
    else
      fail "Health check ${svc} failed (HTTP ${HTTP_STATUS}): ${HTTP_BODY}"
    fi
  done

  # 2) Register unique smoke-test customer
  local ts rand_num email password
  ts="$(date +%s)"
  rand_num="${RANDOM:-1234}"
  email="smoke.${ts}.${rand_num}@demo.local"
  password="Smoke!${ts}${rand_num}"

  local reg_payload
  reg_payload="$(printf '{"firstName":"Smoke","lastName":"Tester","email":"%s","password":"%s"}' "$email" "$password")"
  http_req "POST" "${BASE_URL}/api/v1/auth/register" "$reg_payload"
  [[ "$HTTP_STATUS" == "200" || "$HTTP_STATUS" == "201" ]] || fail "Register failed (HTTP ${HTTP_STATUS}): ${HTTP_BODY}"
  pass "Registered smoke user (${email})"

  # 3) Authenticate
  local auth_payload token
  auth_payload="$(printf '{"email":"%s","password":"%s"}' "$email" "$password")"
  http_req "POST" "${BASE_URL}/api/v1/auth/authenticate" "$auth_payload"
  [[ "$HTTP_STATUS" == "200" ]] || fail "Authenticate failed (HTTP ${HTTP_STATUS}): ${HTTP_BODY}"
  token="$(json_get_string "$HTTP_BODY" "token")"
  [[ -n "$token" ]] || fail "JWT token missing in authenticate response."
  pass "Authenticated and received JWT"

  # 4) Search Elasticsearch for seeded DEMO products
  local product_id=""
  http_req "GET" "${BASE_URL}/api/v1/products/search?keyword=DEMO" "" "$token"
  if [[ "$HTTP_STATUS" == "200" ]]; then
    product_id="$(pick_in_stock_product_id "$HTTP_BODY")"
  fi
  if [[ -n "$product_id" ]]; then
    pass "Elasticsearch search returned in-stock DEMO product (id=${product_id})"
  else
    warn "Search for 'DEMO' returned no in-stock product; falling back to GET /api/v1/products."
    http_req "GET" "${BASE_URL}/api/v1/products" "" "$token"
    [[ "$HTTP_STATUS" == "200" ]] || fail "GET /api/v1/products failed (HTTP ${HTTP_STATUS}): ${HTTP_BODY}"
    product_id="$(pick_in_stock_product_id "$HTTP_BODY")"
    [[ -n "$product_id" ]] || fail "No in-stock products found. Run 'bash scripts/seed-demo.sh' first."
    pass "Selected in-stock product from catalog (id=${product_id})"
  fi

  # 5) Capture stock before order
  http_req "GET" "${BASE_URL}/api/v1/products/${product_id}" "" "$token"
  [[ "$HTTP_STATUS" == "200" ]] || fail "GET /api/v1/products/${product_id} failed (HTTP ${HTTP_STATUS})"
  local stock_before
  stock_before="$(json_get_num "$HTTP_BODY" "stockQuantity")"
  [[ -n "$stock_before" ]] || fail "Could not read stockQuantity for product ${product_id}."

  # 6) Add item to cart
  local cart_payload
  cart_payload="$(printf '{"productId":%s,"quantity":1}' "$product_id")"
  http_req "POST" "${BASE_URL}/api/v1/cart/items" "$cart_payload" "$token"
  [[ "$HTTP_STATUS" == "200" || "$HTTP_STATUS" == "201" ]] || fail "Add to cart failed (HTTP ${HTTP_STATUS}): ${HTTP_BODY}"
  pass "Added product ${product_id} (qty=1) to cart"

  # 7) Create order with Idempotency-Key
  local idem_key="smoke-order-${ts}-${rand_num}"
  http_req "POST" "${BASE_URL}/api/v1/orders" "" "$token" "$idem_key"
  [[ "$HTTP_STATUS" == "201" ]] || fail "POST /api/v1/orders expected 201, got ${HTTP_STATUS}: ${HTTP_BODY}"
  local order_id order_status
  order_id="$(json_get_num "$HTTP_BODY" "id")"
  order_status="$(json_get_string "$HTTP_BODY" "status")"
  [[ -n "$order_id" ]] || fail "Order id missing in response: ${HTTP_BODY}"
  pass "Created order id=${order_id} (initial status=${order_status})"

  # 8) Poll until order reaches COMPLETED (Outbox -> RabbitMQ -> Payment)
  local elapsed=0 timeout=30
  while [[ "$order_status" != "COMPLETED" ]] && (( elapsed < timeout )); do
    sleep 2
    elapsed=$((elapsed + 2))
    http_req "GET" "${BASE_URL}/api/v1/orders/${order_id}" "" "$token"
    [[ "$HTTP_STATUS" == "200" ]] || fail "GET /api/v1/orders/${order_id} failed (HTTP ${HTTP_STATUS}): ${HTTP_BODY}"
    order_status="$(json_get_string "$HTTP_BODY" "status")"
    if [[ "$order_status" == "CANCELLED" ]]; then
      fail "Order ${order_id} ended in CANCELLED state."
    fi
  done

  if [[ "$order_status" != "COMPLETED" ]]; then
    fail "Order ${order_id} stayed '${order_status}' after ${timeout}s. Check RabbitMQ & payment-service logs."
  fi
  pass "Order ${order_id} transitioned to COMPLETED within ${elapsed}s"

  # 9) Verify stock decremented
  http_req "GET" "${BASE_URL}/api/v1/products/${product_id}" "" "$token"
  if [[ "$HTTP_STATUS" == "200" ]]; then
    local stock_after
    stock_after="$(json_get_num "$HTTP_BODY" "stockQuantity")"
    if [[ -n "$stock_after" && "$stock_after" -eq $((stock_before - 1)) ]]; then
      pass "Stock decremented accurately (${stock_before} -> ${stock_after})"
    else
      warn "Stock check mismatch (before=${stock_before}, after=${stock_after:-unknown}). Verify cache invalidation."
    fi
  fi

  # 10) Verify order appears in user history
  http_req "GET" "${BASE_URL}/api/v1/orders" "" "$token"
  [[ "$HTTP_STATUS" == "200" ]] || fail "GET /api/v1/orders failed (HTTP ${HTTP_STATUS})"
  if printf '%s' "$HTTP_BODY" | grep -qE "\"id\"[[:space:]]*:[[:space:]]*${order_id}([^0-9]|$)"; then
    pass "Order ${order_id} appears in GET /api/v1/orders"
  else
    fail "Order ${order_id} missing from GET /api/v1/orders"
  fi

  printf '\nAll smoke checks passed (%d checks).\n' "$PASSED"
  printf 'UI URLs:\n'
  printf '  Swagger UI : %s/swagger-ui/index.html\n' "$CORE_URL"
  printf '  Zipkin     : http://localhost:9411\n'
  printf '  RabbitMQ   : http://localhost:15672\n'
  printf '  Grafana    : http://localhost:3000\n'
}

main "$@"