package com.enerjy.bankService.trace;

/** Статус шага сценария (§4.3). */
public enum StepStatus {
    PENDING,
    RUNNING,
    DONE,
    EMPTY,
    FAILED_RETRYABLE,
    FAILED_FATAL,
    SKIPPED_NEEDS_INPUT
}
