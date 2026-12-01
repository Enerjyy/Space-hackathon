#!/usr/bin/env bash
# ============================================================================
# Прогрев NLU-кэша (Wave 5, Stage 4; docs/CACHE_PLAN.md §8).
#
# Отправляет demo-фразы в веб-канал (/api/chat/messages) под фиксированным
# demo-пользователем, чтобы прогреть кэш ДО демо:
#   - фразы БЕЗ слотов  -> глобальный кэш (nlu_cache_global);
#   - фразы СО слотами  -> кэш демо-пользователя (nlu_cache_user) + user_entities.
#
# Требует поднятого bankservice (./scripts/demo.sh up) и прогретой Ollama
# (./scripts/demo.sh warm) — прогрев идёт через реальный NLU-разбор.
#
# Команды:
#   ./scripts/warmup-cache.sh [base-url]   # base-url по умолчанию http://localhost:8090
#
# После прогрева метрики:  ./scripts/demo.sh metrics
# ============================================================================
set -euo pipefail

BASE="${1:-${BASE_URL:-http://localhost:90}}"
DEMO_USER="${DEMO_USER_KEY:-demo-user}"

# Фразы без слотов -> глобальный кэш.
SLOTLESS=(
  "привет"
  "спрогнозируй денежный поток"
  "покажи транзакции"
  "почему ты так решил"
  "что ты умеешь"
)

# Фразы со слотами -> кэш демо-пользователя + user_entities.
SLOTTED=(
  "заплати 193000003 1200 рублей за поставку"
  "покажи поступления за июль 2026"
  "переведи 500 рублей на 194000004 за аренду"
)

post() {
  local chat="$1" text="$2"
  curl -s -X POST "$BASE/api/chat/messages" \
    -H 'Content-Type: application/json' \
    --data "{\"chatId\":\"$chat\",\"text\":\"$text\"}" >/dev/null
}

echo "Прогрев NLU-кэша через $BASE (demo-пользователь '$DEMO_USER')..."

echo "— фразы без слотов (глобальный кэш) —"
for phrase in "${SLOTLESS[@]}"; do
  echo "  • $phrase"
  post "$DEMO_USER" "$phrase"
done

echo "— фразы со слотами (кэш пользователя + user_entities) —"
for phrase in "${SLOTTED[@]}"; do
  echo "  • $phrase"
  post "$DEMO_USER" "$phrase"
done

echo "Готово. Метрики:"
curl -s "$BASE/api/admin/cache/metrics" || true
echo
echo "Проверка: повторите любую фразу — ответ придёт из кэша (llm_calls_saved не растёт,"
echo "а hit растёт). См. ./scripts/demo.sh metrics"