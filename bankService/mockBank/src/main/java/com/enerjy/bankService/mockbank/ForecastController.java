package com.enerjy.bankService.mockbank;

import com.enerjy.bankService.bank.Envelope;
import com.enerjy.bankService.bank.ForecastRequest;
import com.enerjy.bankService.bank.ForecastResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** POST /forecast (MOCK_BANK_PLAN §4). */
@RestController
@RequiredArgsConstructor
public class ForecastController {

    private final BankService bank;

    @PostMapping("/forecast")
    public Envelope<ForecastResponse> forecast(@RequestBody ForecastRequest request) {
        return bank.getForecast(request);
    }
}