package com.enerjy.bankService.chat.service;

import com.enerjy.bankService.chat.dto.MessageDto;
import java.util.List;

public interface AssistantEngine {
    AssistantReply reply(ConversationContext ctx);
    
    record ConversationContext(
        List<MessageDto> history,
        String userText,
        String callbackPayload,
        String userId
    ) {}
    
    record AssistantReply(
        String text,
        MessageDto.InfoCardDto card,
        List<List<MessageDto.KeyboardButtonDto>> keyboard
    ) {}
}