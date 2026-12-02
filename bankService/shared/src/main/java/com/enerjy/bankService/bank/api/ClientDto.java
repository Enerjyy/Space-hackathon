package com.enerjy.bankService.bank.api;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/** Клиент банка (GET /api/v1/clients/{id}) — поля дословно по спецификации архива. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ClientDto(
        long id,
        String name,
        Branch branch,
        String unp,
        Type type,
        LawAddress lawAddress,
        Contacts contacts,
        List<String> accounts) {

    public record Branch(int id, String bic, String nameBic) {
    }

    public record Type(Integer id, String nameShort, String description) {
    }

    public record LawAddress(String address, String country, String region, String zip) {
    }

    public record Contacts(String chiefName, String chiefPhone) {
    }
}
