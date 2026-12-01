#!/usr/bin/env bash
# Глубокая проверка приложения через веб-канал (REST /api/chat).
# Токен Telegram не нужен: сообщения идут через WebChatChannel -> оркестратор.
set -u
# bankservice (8090) не публикуется на хост — ходим через nginx фронтенда (порт 90),
# который проксирует /api/ -> bankservice:8090 (см. docker-compose.yml + nginx.conf).
BASE="${BASE_URL:-http://localhost:90}"
# Админ-API мок-банка (mode/latency/reset) — порт 8100.
MOCK_BANK_URL="${MOCK_BANK_URL:-http://localhost:8100}"
PASS=0; FAIL=0
say()  { printf '\n\033[1m== %s ==\033[0m\n' "$1"; }
ok()   { printf '  \033[32mOK\033[0m  %s\n' "$1"; PASS=$((PASS+1)); }
bad()  { printf '  \033[31mFAIL\033[0m %s\n' "$1"; FAIL=$((FAIL+1)); }

chat() { # chatId text -> response text (agent)
  local cid="$1" txt="$2"
  curl -s -X POST "$BASE/api/chat/messages" -H 'Content-Type: application/json' \
    --data "{\"chatId\":\"$cid\",\"text\":\"$txt\"}" >/dev/null
  # забираем последнее сообщение агента из транскрипта
  curl -s "$BASE/api/chat/messages?chatId=$cid" \
    | python3 -c 'import sys,json;
d=json.load(sys.stdin);
a=[m for m in d if m.get("senderName")=="web-agent"];
print(a[-1]["text"] if a else "")'
}

metrics() { curl -s "$BASE/api/admin/cache/metrics"; }
mode()    { curl -s -X POST "$MOCK_BANK_URL/admin/mode" -H 'Content-Type: application/json' --data "$1"; }

say "0. Health / channels"
CH=$(curl -s "$BASE/api/chat/channels")
echo "  channels: $CH"
echo "$CH" | grep -q '"web"' && ok "web-канал зарегистрирован" || bad "web-канал не найден"

say "1. Поиск (happy)"
R=$(chat "t1" "покажи транзакции за июль 2026")
echo "  -> ${R:0:120}"
echo "$R" | grep -qE 'Нашёл|ничего не найдено' && ok "поиск отвечает" || bad "поиск: неожиданный ответ"

say "2. Платёж + подтверждение «да» (инвариант 1)"
R=$(chat "t2" "заплати 193000003 1200 рублей за поставку")
echo "  -> ${R:0:120}"
echo "$R" | grep -q 'Черновик платежа создан' && ok "черновик создан" || bad "черновик не создан"
R=$(chat "t2" "да")
echo "  -> ${R:0:120}"
echo "$R" | grep -qE 'Платёж исполнен|paymentId' && ok "платёж исполнен после «да»" || bad "платёж не исполнен"

say "3. Платёж + «нет» (ничего не уходит)"
R=$(chat "t3" "заплати 193000003 500 рублей за аренду")
R=$(chat "t3" "нет")
echo "  -> ${R:0:120}"
echo "$R" | grep -qE 'Отменил|деньги не списывались' && ok "«нет» -> отмена" || bad "«нет»: неожиданный ответ"

say "4. Прогноз (гибрид, dataGaps)"
R=$(chat "t4" "спрогнозируй денежный поток")
echo "  -> ${R:0:120}"
echo "$R" | grep -qE 'прогноз|Прогноз|недостаточно|Недостаточно' && ok "прогноз отвечает" || bad "прогноз: неожиданный ответ"

say "5. Объяснимость «почему?»"
R=$(chat "t2" "почему ты так решил?")
echo "  -> ${R:0:120}"
echo "$R" | grep -qE 'Разбор|факт|допущени|Итого' && ok "объяснение собрано" || bad "объяснение: неожиданный ответ"

say "6. Ошибка 500 (error500) + retry + вежливый отказ"
mode '{"mode":"error500"}' >/dev/null
R=$(chat "t6" "покажи транзакции за август")
echo "  -> ${R:0:140}"
echo "$R" | grep -qE 'ошибкой|не выдум|попробуйте' && ok "500 -> вежливый отказ без выдумок" || bad "500: неожиданный ответ"
mode '{"mode":"happy"}' >/dev/null

say "7. Пустой поиск (empty)"
mode '{"mode":"empty"}' >/dev/null
R=$(chat "t7" "покажи транзакции за июль")
echo "  -> ${R:0:140}"
echo "$R" | grep -qE 'ничего не найдено|честный пустой' && ok "empty -> честный пустой ответ" || bad "empty: неожиданный ответ"
mode '{"mode":"happy"}' >/dev/null

say "8. Кэш NLU: повтор и перефраз (llm_calls_saved растёт)"
M1=$(metrics); echo "  metrics до: $M1"
R1=$(chat "t8" "спрогнозируй денежный поток")   # прогрев (точный кэш, 0 LLM)
R2=$(chat "t8" "спрогнозируй денежный поток")   # повтор -> точный hit
R3=$(chat "t8" "выведи денежный прогноз")        # перефраз -> fuzzy/валидатор
M2=$(metrics); echo "  metrics после: $M2"
S1=$(echo "$M1" | python3 -c 'import sys,json;print(json.load(sys.stdin).get("llmCallsSaved",0))' 2>/dev/null||echo 0)
S2=$(echo "$M2" | python3 -c 'import sys,json;print(json.load(sys.stdin).get("llmCallsSaved",0))' 2>/dev/null||echo 0)
[ "${S2:-0}" -gt "${S1:-0}" ] 2>/dev/null && ok "llm_calls_saved вырос ($S1 -> $S2)" || bad "llm_calls_saved не вырос ($S1 -> $S2)"

say "9. Смена контрагента -> детерминированный miss (полный разбор)"
R=$(chat "t9" "заплати 193000003 1200 рублей за поставку")  # кэш знает 193000003
R=$(chat "t9" "заплати 194000004 1200 рублей за поставку")  # другой контрагент -> miss
echo "  -> ${R:0:120}"
echo "$R" | grep -qE 'Черновик|Нужны детали|платёж' && ok "смена контрагента обработана (miss -> разбор)" || bad "смена контрагента: неожиданный ответ"

say "10. Веб-канал = оркестратор (не эхо): транскрипт содержит и user, и agent"
T=$(curl -s "$BASE/api/chat/messages?chatId=t2")
echo "$T" | grep -q 'web-user' && echo "$T" | grep -q 'web-agent' && ok "транскрипт web-user + web-agent" || bad "транскрипт некорректен"

say "11. Админ-эндпоинт mock.mode без рестарта (мок-банк :8100)"
CUR=$(curl -s "$MOCK_BANK_URL/admin/mode")
echo "  current: $CUR"
echo "$CUR" | grep -q '"mode"' && ok "GET /admin/mode мок-банка работает" || bad "admin mode мок-банка недоступен"

say "12. Метрики кэша (финал)"
metrics; echo

printf '\n\033[1mИТОГО: PASS=%d FAIL=%d\033[0m\n' "$PASS" "$FAIL"
[ "$FAIL" -eq 0 ]