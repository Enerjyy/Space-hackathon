package com.enerjy.bankService.bank.api;

import com.enerjy.bankService.bank.ContractValidator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Этап 1 фичи нечёткого поиска (ADR-17): схемы поискового эндпоинта
 * {@code POST /api/v1/search} существуют и валидируют запрос/ответ; ошибки —
 * в форматах архива {@code error-flat} / {@code error-balance} (ADR-12+).
 */
class UniversalSearchContractTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static Path schemas() {
        for (Path candidate : List.of(
                Path.of("../contracts/bank-api/schemas").toAbsolutePath().normalize(),
                Path.of("../../contracts/bank-api/schemas").toAbsolutePath().normalize(),
                Path.of("contracts/bank-api/schemas").toAbsolutePath().normalize())) {
            if (Files.isDirectory(candidate)) {
                return candidate.normalize();
            }
        }
        throw new IllegalStateException("Не найден каталог contracts/bank-api/schemas");
    }

    private static void validate(String schemaFile, String json) throws IOException {
        ContractValidator.validate(schemas().resolve(schemaFile).toUri(), json);
    }

    @Test
    void searchSchemasExist() {
        for (String name : List.of("universal-search-request.schema.json",
                "universal-search-response.schema.json",
                "error-flat.schema.json", "error-balance.schema.json")) {
            assertTrue(Files.isRegularFile(schemas().resolve(name)), name);
        }
    }

    @Test
    void searchRequestIsValidBySchema() throws IOException {
        validate("universal-search-request.schema.json", "{\"q\":\"белтранс\"}");
        validate("universal-search-request.schema.json",
                "{\"q\":\"Белтрансгаз\",\"entityTypes\":[\"DOCUMENT\",\"COUNTERPARTY\"],\"limit\":10}");
    }

    @Test
    void searchRequestRejectsEmptyQueryAndUnknownTypes() throws IOException {
        for (String bad : List.of(
                "{\"q\":\"\"}",
                "{}",
                "{\"q\":\"x\",\"entityTypes\":[\"PAYMENT\"]}",
                "{\"q\":\"x\",\"unknown\":1}")) {
            try {
                validate("universal-search-request.schema.json", bad);
                throw new AssertionError("Схема пропустила невалидный запрос: " + bad);
            } catch (com.enerjy.bankService.bank.ContractValidator.ContractViolation expected) {
                // ожидаемо
            }
        }
    }

    @Test
    void searchResponseIsValidBySchema() throws IOException {
        validate("universal-search-response.schema.json", "{\"matches\":[]}");
        validate("universal-search-response.schema.json", """
                {"matches":[
                  {"entityType":"DOCUMENT","id":"DOC-1001","title":"Платёжное поручение 12",
                   "fields":{"purpose":"Оплата за такси","counterparty":"ОАО \\"Белтрансгаз\\""}},
                  {"entityType":"COUNTERPARTY","id":"CP-15","title":"ОАО \\"Белтрансгаз\\"",
                   "fields":{"unp":"1000000001"}},
                  {"entityType":"CLIENT","id":"2000000020","title":"ИП Иванов"},
                  {"entityType":"ACCOUNT","id":"BY11BPSB30120000000000000001","title":"BY11…001"}
                ]}""");
    }

    @Test
    void searchResponseRejectsUnknownEntityTypeAndExtraProperties() throws IOException {
        for (String bad : List.of(
                "{\"matches\":[{\"entityType\":\"PAYMENT\",\"id\":\"1\",\"title\":\"x\"}]}",
                "{\"matches\":[{\"entityType\":\"CLIENT\",\"id\":\"1\"}]}",
                "{\"matches\":[],\"extra\":true}")) {
            try {
                validate("universal-search-response.schema.json", bad);
                throw new AssertionError("Схема пропустила невалидный ответ: " + bad);
            } catch (com.enerjy.bankService.bank.ContractValidator.ContractViolation expected) {
                // ожидаемо
            }
        }
    }

    @Test
    void errorSchemasMatchArchiveFormats() throws IOException {
        JsonNode flat = MAPPER.readTree("""
                {"timestamp":"2026-12-02T10:00:00Z","status":500,"error":"Internal Server Error",
                 "message":"boom","path":"/api/v1/search"}""");
        validate("error-flat.schema.json", MAPPER.writeValueAsString(flat));

        JsonNode balance = MAPPER.readTree("""
                {"timestamp":"2026-12-02T10:00:00Z","requestId":"req-1",
                 "error":{"code":"INTERNAL","message":"boom"}}""");
        validate("error-balance.schema.json", MAPPER.writeValueAsString(balance));
    }
}
