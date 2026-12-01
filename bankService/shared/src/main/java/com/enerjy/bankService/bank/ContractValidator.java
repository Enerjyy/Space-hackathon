package com.enerjy.bankService.bank;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaValidatorsConfig;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.util.Set;

/**
 * Валидация JSON-контрактов по JSON Schema (§4.1).
 * Используется на границе адаптера (Wave 2) и в тесте fixtures (Wave 1).
 *
 * Сериализация DTO идёт Jackson 3 (tools.jackson, как во всём Boot 4);
 * сам валидатор networknt работает на Jackson 2, поэтому строка перекладывается
 * между мапперами — это единственное место стыка двух Jackson.
 */
public final class ContractValidator {

    private static final JsonSchemaFactory FACTORY =
            JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012);

    private static final ObjectMapper JACKSON2 = new ObjectMapper();
    private static final JsonMapper JACKSON3 = JsonMapper.builder().build();

    private ContractValidator() {
    }

    /**
     * Валидирует строку JSON по схеме из classpath/файловой системы.
     * Относительные $ref резолвятся относительно базового URI схемы.
     *
     * @param schemaUri URI схемы (file:/... или classpath: переводится в URI заранее)
     * @param json      проверяемый JSON
     * @throws ContractViolation если JSON не соответствует схеме
     */
    public static void validate(URI schemaUri, String json) {
        SchemaValidatorsConfig config = SchemaValidatorsConfig.builder().build();
        JsonSchema schema = FACTORY.getSchema(SchemaLocation.of(schemaUri.toString()), config);
        JsonNode node;
        try {
            node = JACKSON2.readTree(json);
        } catch (Exception e) {
            throw new ContractViolation("JSON не разбирается: " + e.getMessage());
        }
        Set<ValidationMessage> violations = schema.validate(node);
        if (!violations.isEmpty()) {
            throw new ContractViolation("Схема " + schemaUri + " нарушена: " + violations);
        }
    }

    /** Сериализует объект в JSON (Jackson 3) — для валидации DTO по схеме. */
    public static String toJson(Object dto) {
        return JACKSON3.writeValueAsString(dto);
    }

    /** Нарушение контракта. */
    public static final class ContractViolation extends RuntimeException {
        public ContractViolation(String message) {
            super(message);
        }
    }
}
