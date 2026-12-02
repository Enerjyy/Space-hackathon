package com.enerjy.bankService.agent;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Этап 4 (ADR-17), инварианты 2/4 — структурные проверки границ модели:
 * <ul>
 *   <li>модель не ищет в БД и не вызывает API: {@code NluExtractor} и
 *       {@code agent/llm/*} не ссылаются на поисковые сервисы/порты/JDBC,
 *       LLM-HTTP встречается только в {@code agent/llm/OllamaLlmClient},
 *       поисковые вызовы ({@code UniversalSearchService}) — только из
 *       оркестратора/поискового слоя/порта;</li>
 *   <li>данные API не попадают в промпты: ни один УНП/IBAN из
 *       {@code bank-api/generated} не встречается в текстах промптов и в
 *       {@code PromptTemplates}/{@code NluExtractor} (ADR-16, ADR-11).</li>
 * </ul>
 * Сканирование исходников по правилам `docs/VERIFY_PROMPT.md` §3 п.11.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ModelBoundaryTest {

    private static final Path MAIN_JAVA = Path.of("src/main/java");
    private static final Path PROMPTS = Path.of("src/main/resources/prompts");
    private static final Path GENERATED = Path.of("../bank-api/generated");

    private Map<Path, String> sources;

    @BeforeAll
    void readSources() throws IOException {
        assumeTrue(Files.isDirectory(MAIN_JAVA),
                "запуск из корня модуля bankService (gradle test) — иначе skip");
        sources = walk(MAIN_JAVA);
    }

    private static Map<Path, String> walk(Path root) throws IOException {
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(p -> p.toString().endsWith(".java"))
                    .collect(java.util.stream.Collectors.toUnmodifiableMap(
                            p -> p, p -> readFile(p)));
        }
    }

    private static String readFile(Path p) {
        try {
            return Files.readString(p);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    // ==================== инвариант 2: модель не ищет и не вызывает API ====================

    @Test
    void nluAndLlmLayerNeverTouchesSearchPortOrJdbc() {
        List<String> forbidden = List.of(
                "BankApiPort", "BankPort", "UniversalSearchService", "LocalSearchService",
                "SearchHit", "JdbcTemplate", "BankApiDataset", "InMemoryBankApiAdapter");
        List<Path> modelLayer = sources.keySet().stream()
                .filter(p -> p.toString().contains("agent/nlu")
                        || p.toString().contains("agent/llm"))
                .toList();
        assertFalse(modelLayer.isEmpty(), "слои модели найдены");
        for (Path file : modelLayer) {
            String src = sources.get(file);
            for (String token : forbidden) {
                assertFalse(src.contains(token),
                        file + " не должен ссылаться на " + token
                                + " (модель не ищет в БД и не вызывает API — инвариант 2)");
            }
        }
    }

    @Test
    void directHttpClientsOnlyInLlmClientAndBankAdapter() {
        // Инвариант 4 (VERIFY_PROMPT §3 п.11): прямые HTTP-клиенты/Ollama-запросы —
        // только в agent/llm (модель), bank/ (адаптеры банка) и chat/telegram
        // (Bot API канала). Иначе — точка обхода LlmClient/порта.
        List<String> httpAllowed = List.of("agent/llm/", "bank/", "chat/telegram/");
        List<String> httpMarkers = List.of(
                "java.net.http", "HttpClient", "RestTemplate", "WebClient");
        List<Path> offenders = new ArrayList<>();
        sources.forEach((file, src) -> {
            String rel = file.toString().replace('\\', '/');
            // Ollama-эндпоинт (11434) — только в agent/llm, без исключений.
            if (src.contains("11434") && !rel.contains("agent/llm/")) {
                offenders.add(file);
                return;
            }
            if (httpAllowed.stream().anyMatch(rel::contains)) {
                return;
            }
            for (String marker : httpMarkers) {
                if (src.contains(marker)) {
                    offenders.add(file);
                    break;
                }
            }
        });
        assertTrue(offenders.isEmpty(),
                "прямой HTTP вне LlmClient/адаптера банка/канала: " + offenders);
    }

    @Test
    void universalSearchInvokedOnlyFromOrchestratorSearchLayerAndPort() {
        // Поисковые вызовы (инвариант 2, ADR-17): только оркестратор, поисковый
        // слой, порт/адаптеры. Ни nlu/llm, ни каналы чата поиск не вызывают.
        List<String> allowed = List.of(
                "agent/AgentOrchestrator.java",
                "agent/search/",
                "bank/api/");
        List<Path> offenders = new ArrayList<>();
        sources.forEach((file, src) -> {
            if (!src.contains("UniversalSearchService") && !src.contains("OP_UNIVERSAL_SEARCH")) {
                return;
            }
            String rel = file.toString().replace('\\', '/');
            if (allowed.stream().noneMatch(rel::contains)) {
                offenders.add(file);
            }
        });
        assertTrue(offenders.isEmpty(),
                "поисковые вызовы вне оркестратора/порта (инвариант 2): " + offenders);
    }

    // ==================== ADR-16: данные API не попадают в промпты ====================

    @Test
    void apiFactsNeverAppearInPromptsOrModelLayer() throws IOException {
        assumeTrue(Files.isDirectory(GENERATED),
                "bank-api/generated недоступен — проверка промптов скипнута");
        // Соберём синтетические реквизиты из данных API: УНП (9 цифр), IBAN, номера документов.
        List<String> apiValues = new ArrayList<>();
        Pattern unp = Pattern.compile("\"(?:unp|identificationNumber)\"\\s*:\\s*\"?([0-9]{9})\"?");
        Pattern iban = Pattern.compile("\"(?:iban|accountNumber|account)\"\\s*:\\s*\"(BY[0-9A-Z]{26})\"");
        try (Stream<Path> files = Files.walk(GENERATED)) {
            files.filter(p -> p.toString().endsWith(".json")).forEach(p -> {
                String json = readFile(p);
                Matcher m = unp.matcher(json);
                while (m.find()) {
                    apiValues.add(m.group(1));
                }
                Matcher i = iban.matcher(json);
                while (i.find()) {
                    apiValues.add(i.group(1));
                }
            });
        }
        assumeTrue(!apiValues.isEmpty(), "реквизиты не извлечены — генератор изменил формат");

        List<Path> toCheck = new ArrayList<>();
        if (Files.isDirectory(PROMPTS)) {
            try (Stream<Path> files = Files.walk(PROMPTS)) {
                files.filter(p -> p.toString().endsWith(".md")).forEach(toCheck::add);
            }
        }
        toCheck.add(MAIN_JAVA.resolve("com/enerjy/bankService/agent/llm/PromptTemplates.java"));
        toCheck.add(MAIN_JAVA.resolve("com/enerjy/bankService/agent/nlu/NluExtractor.java"));

        for (Path file : toCheck) {
            assumeTrue(Files.exists(file), file + " отсутствует");
            String content = readFile(file);
            for (String value : apiValues) {
                assertFalse(content.contains(value),
                        "реквизит из API (" + value + ") найден в " + file
                                + " — данные API не должны попадать в промпты (ADR-16)");
            }
        }
        assertFalse(toCheck.isEmpty(), "есть файлы для проверки");
    }
}
