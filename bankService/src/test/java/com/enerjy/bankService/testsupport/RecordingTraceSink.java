package com.enerjy.bankService.testsupport;

import com.enerjy.bankService.trace.FactSource;
import com.enerjy.bankService.trace.TraceSink;

import java.util.ArrayList;
import java.util.List;

/** Записывающий TraceSink для юнит-тестов мока (без БД). */
public class RecordingTraceSink implements TraceSink {

    public record ApiCall(String operation, String requestBody, String responseBody,
                          String envelopeStatus, String errorCode, boolean isMock) {
    }

    public record Evidence(String field, String value, FactSource source, String origin) {
    }

    public final List<ApiCall> calls = new ArrayList<>();
    public final List<Evidence> evidence = new ArrayList<>();

    @Override
    public long recordApiCall(String operation, String requestBody, String responseBody,
                              String envelopeStatus, String errorCode, boolean isMock) {
        calls.add(new ApiCall(operation, requestBody, responseBody, envelopeStatus, errorCode, isMock));
        return calls.size();
    }

    @Override
    public void recordEvidence(String field, String value, FactSource source, String origin) {
        evidence.add(new Evidence(field, value, source, origin));
    }
}
