package com.enerjy.bankService.bank.api;

import com.enerjy.bankService.bank.ContractValidator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Этап 5A (дословные fixtures) / Этап 3 (контрактные тесты): каждый файл
 * fixtures из docx и каждый файл ×10-набора валиден по JSON Schema из
 * {@code contracts/bank-api/schemas} (ADR-12+).
 */
class BankApiContractFixturesTest {

    private static Path bankApiRoot() {
        for (String candidate : new String[]{"bank-api", "../bank-api", "../../bank-api"}) {
            Path path = Path.of(candidate);
            if (Files.isDirectory(path)) {
                return path.toAbsolutePath().normalize();
            }
        }
        throw new IllegalStateException("Не найден каталог bank-api/");
    }

    private static Path schemas() {
        for (Path candidate : List.of(bankApiRoot().resolve("../contracts/bank-api/schemas"),
                Path.of("../contracts/bank-api/schemas").toAbsolutePath().normalize(),
                Path.of("../../contracts/bank-api/schemas").toAbsolutePath().normalize())) {
            if (Files.isDirectory(candidate)) {
                return candidate.normalize();
            }
        }
        throw new IllegalStateException("Не найден каталог contracts/bank-api/schemas");
    }

    private static void validate(String schemaFile, Path jsonFile) throws IOException {
        URI schemaUri = schemas().resolve(schemaFile).toUri();
        ContractValidator.validate(schemaUri, Files.readString(jsonFile));
    }

    static Stream<String> fixtureFiles() throws IOException {
        Path fixtures = bankApiRoot().resolve("fixtures");
        try (Stream<Path> files = Files.list(fixtures)) {
            return files.map(p -> "fixtures/" + p.getFileName())
                    .sorted()
                    .toList()
                    .stream();
        }
    }

    @ParameterizedTest
    @MethodSource("fixtureFiles")
    void docxFixturesAreValidBySchema(String relative) throws IOException {
        Path file = bankApiRoot().resolve(relative);
        String name = file.getFileName().toString();
        if (name.equals("clients.json")) {
            validate("clients-list.schema.json", file);
        } else if (name.equals("counterparties.json")) {
            validate("counterparties-fixture.schema.json", file);
        } else if (name.equals("balances.json")) {
            validate("balances-list.schema.json", file);
        } else if (name.startsWith("documents-")) {
            validate("documents-list.schema.json", file);
        } else {
            throw new IllegalStateException("Неизвестный fixture без схемы: " + name);
        }
    }

    @Test
    void generatedDatasetIsValidBySchema() throws IOException {
        Path generated = bankApiRoot().resolve("generated");
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.isDirectory(generated),
                "×10-набор ещё не сгенерирован (Этап 4)");
        validate("clients-list.schema.json", generated.resolve("clients.json"));
        validate("counterparties-fixture.schema.json", generated.resolve("counterparties.json"));
        validate("balances-list.schema.json", generated.resolve("balances.json"));
        validate("generated-documents.schema.json", generated.resolve("documents.json"));
    }

    @Test
    void documentsArraySchemaMatchesApiResponses() throws IOException {
        // GET /documents возвращает голый массив (spec: «корневой элемент — массив»),
        // поэтому ответ API валидируется documents-array.schema.json, а не fixture-обёрткой.
        Path generated = bankApiRoot().resolve("generated/documents.json");
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.exists(generated),
                "generated/documents.json отсутствует (Этап 4)");
        com.fasterxml.jackson.databind.JsonNode root =
                new com.fasterxml.jackson.databind.ObjectMapper().readTree(generated.toFile());
        com.fasterxml.jackson.databind.JsonNode docsByClient = root.get("documentsByClient");
        assertTrue(docsByClient != null && docsByClient.size() > 0, "нет ни одного клиента с документами");
        com.fasterxml.jackson.databind.JsonNode first =
                docsByClient.get(docsByClient.fieldNames().next());
        ContractValidator.validate(
                schemas().resolve("documents-array.schema.json").toUri(),
                first.toString());
    }

    @Test
    void fixtureNamesAreExactlyTheDocumentedOnes() throws IOException {
        try (Stream<Path> files = Files.list(bankApiRoot().resolve("fixtures"))) {
            List<String> names = files.map(p -> p.getFileName().toString()).sorted().toList();
            assertTrue(names.contains("clients.json"), "clients.json");
            assertTrue(names.contains("counterparties.json"), "counterparties.json");
            assertTrue(names.contains("balances.json"), "balances.json");
            assertTrue(names.stream().filter(n -> n.startsWith("documents-")).count() >= 6,
                    "documents-{clientId}.json для всех клиентов с документами: " + names);
        }
    }
}
