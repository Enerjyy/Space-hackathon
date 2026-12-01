package com.enerjy.bankService.chat.domain;

import lombok.Getter;

@Getter
public enum MessageStatus {
    SENDING, STREAMING, DONE, ERROR
}
