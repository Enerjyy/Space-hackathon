package com.enerjy.bankService.bank;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Доступ к каталогу contracts/ (§4.1): fixtures мок читает с диска,
 * JSON Schema — для валидации на входе и на выходе адаптера.
 * Поиск корня: явный путь из конфигурации, иначе contracts, ../contracts, ../../contracts
 * (запуск из корня репозитория или из bankService/).
 */
public final class Contracts {

    private final Path root;

    public Contracts(String configuredPath) {
        this.root = locate(configuredPath);
    }

    private static Path locate(String configuredPath) {
        if (configuredPath != null && !configuredPath.isBlank()) {
            Path path = Path.of(configuredPath);
            if (Files.isDirectory(path)) {
                return path.toAbsolutePath().normalize();
            }
            throw new IllegalStateException("mock.contracts-path указан, но не найден: " + configuredPath);
        }
        for (String candidate : new String[]{"contracts", "../contracts", "../../contracts"}) {
            Path path = Path.of(candidate);
            if (Files.isDirectory(path)) {
                return path.toAbsolutePath().normalize();
            }
        }
        throw new IllegalStateException(
                "Не найден каталог contracts/ — мок-профиль без контрактов бесполезен");
    }

    public Path getRoot() {
        return root;
    }

    /** Прочитать fixture JSON как строку (для трейса и разбора). */
    public String readFixture(String relative) {
        try {
            return Files.readString(root.resolve(relative));
        } catch (IOException e) {
            throw new IllegalStateException("Не удалось прочитать fixture " + relative, e);
        }
    }

    /** URI схемы для {@link ContractValidator#validate(URI, String)}. */
    public URI schemaUri(String relative) {
        return root.resolve("schemas").resolve(relative).toUri();
    }
}
