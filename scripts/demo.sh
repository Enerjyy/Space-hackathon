#!/usr/bin/env bash
# ============================================================================
# Demo helper — банковский AI-агент (Wave 4).
#
# Переключение режимов сбоев мока (happy|empty|error500|flaky) — минимальными
# действиями, через env/конфиг (без правки кода). Скрипт перезапускает только
# bankservice с нужным MOCK_MODE.
#
# Команды:
#   ./scripts/demo.sh up [profile]     # поднять стек (profile: mock|demo, по умолч. mock)
#   ./scripts/demo.sh warm             # скачать и прогреть модель Ollama
#   ./scripts/demo.sh warmup           # прогреть NLU-кэш demo-фразами (Stage 4)
#   ./scripts/demo.sh mode <mode>      # happy|empty|error500|flaky — переключить режим (мок-банк :8100, без рестарта)
#   ./scripts/demo.sh mode <mode> <op> # то же + per-operation (search|draft-create|draft-confirm|draft-cancel|forecast)
#   ./scripts/demo.sh latency <min> <max> # симуляция задержки мок-банка (демо таймаутов)
#   ./scripts/demo.sh bank-reset       # сброс состояния мок-банка (mb_drafts/mb_payments)
#   ./scripts/demo.sh metrics          # снапшот метрик NLU-кэша (cache_hit_rate, llm_calls_saved)
#   ./scripts/demo.sh logs             # логи bankservice
#   ./scripts/demo.sh status           # состояние контейнеров
#   ./scripts/demo.sh down             # остановить стек
#
# Примеры:
#   SPRING_PROFILES_ACTIVE=demo ./scripts/demo.sh up
#   ./scripts/demo.sh warm
#   ./scripts/demo.sh warmup
#   ./scripts/demo.sh mode happy
#   ./scripts/demo.sh mode error500 draft-confirm
#   ./scripts/demo.sh latency 500 2000
#   ./scripts/demo.sh metrics
# ============================================================================
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

MODEL="${MODEL:-${LLM_MODEL:-qwen2.5:7b-instruct}}"
BASE_URL="${BASE_URL:-http://localhost:90}"
MOCK_BANK_URL="${MOCK_BANK_URL:-http://localhost:8100}"

usage() {
  sed -n '2,29p' "$0" | sed 's/^# \{0,1\}//'
}

need_cmd() {
  command -v "$1" >/dev/null 2>&1 || { echo "Нужна команда '$1' в PATH" >&2; exit 1; }
}

cmd="${1:-help}"
shift || true

case "$cmd" in
  up)
    need_cmd docker
    profile="${1:-${SPRING_PROFILES_ACTIVE:-mock}}"
    echo "Поднимаю стек (профиль $profile, mock.mode=${MOCK_MODE:-happy})..."
    SPRING_PROFILES_ACTIVE="$profile" docker compose up -d --build
    echo "Готово. Дождитесь готовности bankservice: ./scripts/demo.sh status"
    ;;

  warm)
    need_cmd docker
    echo "Скачиваю модель $MODEL (если ещё не в кэше)..."
    docker compose up -d ollama
    docker compose exec -T ollama ollama pull "$MODEL"
    echo "Прогреваю модель (загрузка в RAM)..."
    docker compose exec -T ollama ollama run "$MODEL" "Ответь одним словом: готов" >/dev/null 2>&1 || true
    echo "Модель прогрета. Первый запрос в демо будет быстрым."
    ;;

  warmup)
    need_cmd curl
    "$ROOT/scripts/warmup-cache.sh" "$BASE_URL"
    ;;

  metrics)
    need_cmd curl
    echo "Метрики NLU-кэша ($BASE_URL):"
    curl -s "$BASE_URL/api/admin/cache/metrics"
    echo
    ;;

  mode)
    mode="${1:-happy}"
    op="${2:-}"
    case "$mode" in
      happy|empty|error500|flaky) ;;
      *) echo "Неизвестный режим '$mode' (happy|empty|error500|flaky)" >&2; exit 1 ;;
    esac
    if [ -n "$op" ]; then
      case "$op" in
        search|draft-create|draft-confirm|draft-cancel|forecast) ;;
        *) echo "Неизвестная операция '$op' (search|draft-create|draft-confirm|draft-cancel|forecast)" >&2; exit 1 ;;
      esac
    fi
    # Переключение режима мок-банка БЕЗ рестарта (админ-API мок-банка, :8100).
    need_cmd curl
    body="{\"mode\":\"$mode\""
    [ -n "$op" ] && body="$body,\"operation\":\"$op\""
    body="$body}"
    if curl -s -X POST "$MOCK_BANK_URL/admin/mode" \
         -H 'Content-Type: application/json' --data "$body" 2>/dev/null | grep -q '"mode"'; then
      echo "Режим $mode${op:+ для операции $op} применён без рестарта (мок-банк :8100)."
      curl -s "$MOCK_BANK_URL/admin/mode"; echo
      exit 0
    fi
    echo "Не удалось подключиться к мок-банку ($MOCK_BANK_URL). Поднят ли стек? ./scripts/demo.sh status" >&2
    exit 1
    ;;

  latency)
    need_cmd curl
    min="${1:-0}"; max="${2:-0}"
    curl -s -X POST "$MOCK_BANK_URL/admin/latency" \
      -H 'Content-Type: application/json' --data "{\"minMs\":$min,\"maxMs\":$max}" >/dev/null
    echo "Задержка мок-банка: [$min..$max] ms"
    ;;

  bank-reset)
    need_cmd curl
    curl -s -X POST "$MOCK_BANK_URL/admin/reset" >/dev/null
    echo "Состояние мок-банка сброшено (mb_drafts/mb_payments/flaky)"
    ;;

  logs)
    need_cmd docker
    docker compose logs -f --tail=120 bankservice
    ;;

  status)
    need_cmd docker
    docker compose ps
    ;;

  down)
    need_cmd docker
    docker compose down
    ;;

  help|-h|--help|*)
    usage
    ;;
esac