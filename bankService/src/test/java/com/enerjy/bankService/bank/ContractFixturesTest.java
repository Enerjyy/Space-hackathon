package com.enerjy.bankService.bank;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 1: каждый fixture из contracts/ обязан быть валидным по своей JSON Schema.
 * Карта fixture -> схема задана явно, чтобы расхождение имени/содержимого
 * ловилось тестом, а не ревью.
 */
class ContractFixturesTest {

    /** Корень contracts/: рядом с репозиторием (bankService/../contracts). */
    private static final Path CONTRACTS = findContractsRoot();

    private static Path findContractsRoot() {
        for (String candidate : new String[]{"contracts", "../contracts", "../../contracts"}) {
            Path path = Path.of(candidate);
            if (Files.isDirectory(path)) {
                return path.toAbsolutePath().normalize();
            }
        }
        throw new IllegalStateException("Не найден каталог contracts/ рядом с bankService");
    }

    private static URI schema(String relative) {
        return CONTRACTS.resolve("schemas").resolve(relative).toUri();
    }

    private static String fixture(String relative) throws Exception {
        Path path = CONTRACTS.resolve(relative);
        assertTrue(Files.exists(path), "fixture отсутствует: " + path);
        return Files.readString(path);
    }

    /** Все fixtures, которые перечислены в §4.1, существуют. */
    @Test
    void allFixturesFromTaskMapExist() {
        String[] expected = {
                "transactions/search/request.json",
                "transactions/search/response.ok.json",
                "transactions/search/response.empty.json",
                "transactions/search/response.error.json",
                "payments/draft.create/request.json",
                "payments/draft.create/response.ok.json",
                "payments/draft.create/response.error.json",
                "payments/draft.confirm/request.json",
                "payments/draft.confirm/response.ok.json",
                "payments/draft.confirm/response.error.json",
                "payments/draft.confirm/response.conflict.json",
                "payments/draft.cancel/request.json",
                "payments/draft.cancel/response.ok.json",
                "payments/draft.cancel/response.error.json",
                "forecast/get/request.json",
                "forecast/get/response.ok.json",
                "forecast/get/response.partial.json",
                "forecast/get/response.empty.json",
                "forecast/get/response.error.json"
        };
        for (String rel : expected) {
            assertTrue(Files.exists(CONTRACTS.resolve(rel)), "нет fixture: " + rel);
        }
    }

    /**
     * @param fixture fixture (относительно contracts/)
     * @param schema  схема (относительно contracts/schemas)
     */
    @ParameterizedTest(name = "{0} <-> {1}")
    @CsvSource({
            "transactions/search/request.json, ops/transactions-search-request.schema.json",
            "transactions/search/response.ok.json, ops/transactions-search-response.schema.json",
            "transactions/search/response.empty.json, envelope.schema.json",
            "transactions/search/response.error.json, envelope.schema.json",
            "payments/draft.create/request.json, ops/draft-create-request.schema.json",
            "payments/draft.create/response.ok.json, ops/draft-create-response.schema.json",
            "payments/draft.create/response.error.json, envelope.schema.json",
            "payments/draft.confirm/request.json, ops/draft-confirm-request.schema.json",
            "payments/draft.confirm/response.ok.json, ops/draft-confirm-response.schema.json",
            "payments/draft.confirm/response.error.json, envelope.schema.json",
            "payments/draft.confirm/response.conflict.json, envelope.schema.json",
            "payments/draft.cancel/request.json, ops/draft-cancel-request.schema.json",
            "payments/draft.cancel/response.ok.json, ops/draft-cancel-response.schema.json",
            "payments/draft.cancel/response.error.json, envelope.schema.json",
            "forecast/get/request.json, ops/forecast-get-request.schema.json",
            "forecast/get/response.ok.json, ops/forecast-get-response.schema.json",
            "forecast/get/response.partial.json, ops/forecast-get-response.schema.json",
            "forecast/get/response.empty.json, envelope.schema.json",
            "forecast/get/response.error.json, envelope.schema.json"
    })
    void fixtureMatchesSchema(String fixture, String schemaPath) throws Exception {
        assertDoesNotThrow(() ->
                ContractValidator.validate(schema(schemaPath), fixture(fixture)));
    }

    /** Негативный кейс: испорченный fixture обязан падать по схеме. */
    @Test
    void brokenFixtureFailsValidation() throws Exception {
        String broken = fixture("transactions/search/response.ok.json")
                .replace("\"direction\": \"IN\"", "\"direction\": \"SIDEWAYS\"");
        assertThrows(ContractValidator.ContractViolation.class, () ->
                ContractValidator.validate(schema("ops/transactions-search-response.schema.json"), broken));
    }

    /** DTO сериализуется в JSON, соответствующий схеме (мапперы не разошлись с контрактом). */
    @Test
    void transactionDtoMatchesSchema() throws Exception {
        TransactionDto dto = new TransactionDto(
                "txn-000001", java.time.Instant.parse("2026-11-18T09:12:00Z"),
                1250000, "BYN", TransactionDto.Direction.IN,
                "ООО «Синтетика Плюс»", "191000001",
                "Поступление от покупателя", "BY75SYNT00000000000000000001",
                TransactionDto.Status.BOOKED);
        // DTO -> JSON (Jackson 3) -> полный конверт ответа поиска -> операционная схема
        String itemJson = ContractValidator.toJson(dto);
        String envelopeJson = """
                {"status": "OK",
                 "payload": {"items": [%s], "page": 0, "size": 20, "totalElements": 1, "totalPages": 1},
                 "requestId": "req-test-dto", "ts": "2026-11-21T11:10:00Z"}
                """.formatted(itemJson);
        assertDoesNotThrow(() ->
                ContractValidator.validate(schema("ops/transactions-search-response.schema.json"), envelopeJson));
    }
}
