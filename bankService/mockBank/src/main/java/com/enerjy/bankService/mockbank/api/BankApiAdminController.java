package com.enerjy.bankService.mockbank.api;

import com.enerjy.bankService.bank.api.DocumentDto;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Демо-управление новым API: перевести документ в «Отклонен» (17040).
 * В архиве нет публичного эндпоинта отклонения — только статус в данных.
 */
@RestController
@RequestMapping("/admin/bank-api")
@RequiredArgsConstructor
public class BankApiAdminController {

    private final BankApiService service;

    @PostMapping("/documents/{id}/reject")
    public DocumentDto reject(@PathVariable("id") long id) {
        return service.rejectDocument(id);
    }
}
