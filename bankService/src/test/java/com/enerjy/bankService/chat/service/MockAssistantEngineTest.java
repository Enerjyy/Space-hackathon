package com.enerjy.bankService.chat.service;

import com.enerjy.bankService.chat.domain.MessageStatus;
import com.enerjy.bankService.chat.domain.Role;
import com.enerjy.bankService.chat.dto.MessageDto;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles({"test", "mock"})
class MockAssistantEngineTest {

    @Autowired
    private AssistantEngine assistantEngine;

    @Test
    void greetingResponse() {
        AssistantEngine.ConversationContext ctx = new AssistantEngine.ConversationContext(
                List.of(), "привет", null, "user1");
        
        AssistantEngine.AssistantReply reply = assistantEngine.reply(ctx);
        
        assertNotNull(reply.text());
        assertTrue(reply.text().contains("Привет") || reply.text().contains("помощь"));
        assertNotNull(reply.keyboard());
        assertEquals(2, reply.keyboard().size());
        assertEquals(2, reply.keyboard().get(0).size());
        assertEquals(2, reply.keyboard().get(1).size());
        
        // Check button IDs are stable
        assertEquals("balance", reply.keyboard().get(0).get(0).id());
        assertEquals("spend_month", reply.keyboard().get(0).get(1).id());
        assertEquals("last_ops", reply.keyboard().get(1).get(0).id());
        assertEquals("help", reply.keyboard().get(1).get(1).id());
    }

    @Test
    void balanceResponse() {
        AssistantEngine.ConversationContext ctx = new AssistantEngine.ConversationContext(
                List.of(), "баланс", null, "user1");
        
        AssistantEngine.AssistantReply reply = assistantEngine.reply(ctx);
        
        assertNotNull(reply.text());
        assertTrue(reply.text().contains("128") || reply.text().contains("доступно"));
        assertNotNull(reply.card());
        assertEquals("Доступно на картах", reply.card().title());
        assertEquals("128 540 ₽", reply.card().value());
        assertEquals("•••• 1234", reply.card().caption());
    }

    @Test
    void spendMonthResponse() {
        AssistantEngine.ConversationContext ctx = new AssistantEngine.ConversationContext(
                List.of(), "траты за месяц", null, "user1");
        
        AssistantEngine.AssistantReply reply = assistantEngine.reply(ctx);
        
        assertNotNull(reply.text());
        assertTrue(reply.text().contains("54") || reply.text().contains("траты"));
        assertNotNull(reply.card());
        assertEquals("Траты за ноябрь", reply.card().title());
    }

    @Test
    void transferResponse() {
        AssistantEngine.ConversationContext ctx = new AssistantEngine.ConversationContext(
                List.of(), "перевод 5000", null, "user1");
        
        AssistantEngine.AssistantReply reply = assistantEngine.reply(ctx);
        
        assertNotNull(reply.text());
        assertTrue(reply.text().contains("Перевод") && reply.text().contains("Подтвердить"));
        assertNotNull(reply.keyboard());
        assertEquals(1, reply.keyboard().size());
        assertEquals(2, reply.keyboard().get(0).size());
        assertEquals("confirm", reply.keyboard().get(0).get(0).id());
        assertEquals("cancel", reply.keyboard().get(0).get(1).id());
    }

    @Test
    void callbackBalance() {
        AssistantEngine.ConversationContext ctx = new AssistantEngine.ConversationContext(
                List.of(), null, "balance", "user1");
        
        AssistantEngine.AssistantReply reply = assistantEngine.reply(ctx);
        
        assertNotNull(reply.text());
        assertNotNull(reply.card());
    }

    @Test
    void callbackTransferConfirm() {
        AssistantEngine.ConversationContext ctx = new AssistantEngine.ConversationContext(
                List.of(), null, "transfer_confirm", "user1");
        
        AssistantEngine.AssistantReply reply = assistantEngine.reply(ctx);
        
        assertNotNull(reply.text());
        assertTrue(reply.text().contains("подтверждена") || reply.text().contains("демо"));
    }

    @Test
    void fallbackResponse() {
        AssistantEngine.ConversationContext ctx = new AssistantEngine.ConversationContext(
                List.of(), "完全不懂", null, "user1");
        
        AssistantEngine.AssistantReply reply = assistantEngine.reply(ctx);
        
        assertNotNull(reply.text());
        assertTrue(reply.text().contains("не понял") || reply.text().contains("меню"));
        assertNotNull(reply.keyboard());
    }
}