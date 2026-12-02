package com.enerjy.bankService.chat.api;

import com.enerjy.bankService.chat.domain.MessageStatus;
import com.enerjy.bankService.chat.domain.Role;
import com.enerjy.bankService.chat.dto.ErrorResponse;
import com.enerjy.bankService.chat.dto.MessageDto;
import com.enerjy.bankService.chat.repo.ConversationRepository;
import com.enerjy.bankService.chat.repo.ChatMessageRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles({"test", "mock"})
class ChatApiTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ConversationRepository conversationRepository;

    @Autowired
    private ChatMessageRepository messageRepository;

    @Test
    void createConversation() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/chat/conversations")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")
                .header("X-User-Id", "test-user"))
                .andExpect(status().isCreated())
                .andReturn();

        String response = result.getResponse().getContentAsString();
        var dto = objectMapper.readValue(response, ConversationDto.class);
        
        assertNotNull(dto.id());
        assertEquals("Новый диалог", dto.title());
    }

    @Test
    void createConversationWithTitle() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/chat/conversations")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"My Chat\"}")
                .header("X-User-Id", "test-user"))
                .andExpect(status().isCreated())
                .andReturn();

        String response = result.getResponse().getContentAsString();
        var dto = objectMapper.readValue(response, ConversationDto.class);
        
        assertEquals("My Chat", dto.title());
    }

    @Test
    void emptyTextReturns400() throws Exception {
        // First create conversation
        MvcResult convResult = mockMvc.perform(post("/api/chat/conversations")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")
                .header("X-User-Id", "test-user"))
                .andExpect(status().isCreated())
                .andReturn();

        String convResponse = convResult.getResponse().getContentAsString();
        var convDto = objectMapper.readValue(convResponse, ConversationDto.class);

        // Try to send empty message
        mockMvc.perform(post("/api/chat/messages")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"conversationId\":\"" + convDto.id() + "\",\"text\":\"   \"}")
                .header("X-User-Id", "test-user"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void unknownConversationReturns404() throws Exception {
        UUID randomId = UUID.randomUUID();
        
        mockMvc.perform(post("/api/chat/messages")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"conversationId\":\"" + randomId + "\",\"text\":\"Hello\"}")
                .header("X-User-Id", "test-user"))
                .andExpect(status().isNotFound());
    }

    @Test
    void sseStreamContainsStartDeltaKeyboardDone() throws Exception {
        // Create conversation
        MvcResult convResult = mockMvc.perform(post("/api/chat/conversations")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")
                .header("X-User-Id", "test-user"))
                .andExpect(status().isCreated())
                .andReturn();

        String convResponse = convResult.getResponse().getContentAsString();
        var convDto = objectMapper.readValue(convResponse, ConversationDto.class);

        // Send message and collect SSE events (дожидаемся завершения async-dispatch)
        MvcResult asyncResult = mockMvc.perform(post("/api/chat/messages")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.TEXT_EVENT_STREAM)
                .content("{\"conversationId\":\"" + convDto.id() + "\",\"text\":\"Привет\"}")
                .header("X-User-Id", "test-user"))
                .andExpect(request().asyncStarted())
                .andReturn();
        MvcResult result = mockMvc.perform(asyncDispatch(asyncResult))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM))
                .andReturn();

        String sseResponse = result.getResponse().getContentAsString();

        // Parse SSE events (Spring пишет "event:name" без пробела после двоеточия)
        assertTrue(sseResponse.contains("event:start"));
        assertTrue(sseResponse.contains("event:delta"));
        assertTrue(sseResponse.contains("event:keyboard"));
        assertTrue(sseResponse.contains("event:done"));
    }

    @Test
    void callbackButtonPress() throws Exception {
        // Create conversation
        MvcResult convResult = mockMvc.perform(post("/api/chat/conversations")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")
                .header("X-User-Id", "test-user"))
                .andExpect(status().isCreated())
                .andReturn();

        String convResponse = convResult.getResponse().getContentAsString();
        var convDto = objectMapper.readValue(convResponse, ConversationDto.class);

        // Send first message to get keyboard
        MvcResult async1 = mockMvc.perform(post("/api/chat/messages")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.TEXT_EVENT_STREAM)
                .content("{\"conversationId\":\"" + convDto.id() + "\",\"text\":\"Привет\"}")
                .header("X-User-Id", "test-user"))
                .andExpect(request().asyncStarted())
                .andReturn();
        MvcResult result1 = mockMvc.perform(asyncDispatch(async1))
                .andExpect(status().isOk())
                .andReturn();

        String sse1 = result1.getResponse().getContentAsString();
        assertTrue(sse1.contains("event:keyboard"));

        // Now press callback button (balance)
        MvcResult async2 = mockMvc.perform(post("/api/chat/messages/callback")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.TEXT_EVENT_STREAM)
                .content("{\"conversationId\":\"" + convDto.id() + "\",\"callback\":\"balance\"}")
                .header("X-User-Id", "test-user"))
                .andExpect(request().asyncStarted())
                .andReturn();
        MvcResult result2 = mockMvc.perform(asyncDispatch(async2))
                .andExpect(status().isOk())
                .andReturn();

        String sse2 = result2.getResponse().getContentAsString();
        assertTrue(sse2.contains("event:card"));
        assertTrue(sse2.contains("event:keyboard"));
        assertTrue(sse2.contains("event:done"));
    }

    @Test
    void repeatCallbackReturns409() throws Exception {
        // Create conversation
        MvcResult convResult = mockMvc.perform(post("/api/chat/conversations")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")
                .header("X-User-Id", "test-user"))
                .andExpect(status().isCreated())
                .andReturn();

        String convResponse = convResult.getResponse().getContentAsString();
        var convDto = objectMapper.readValue(convResponse, ConversationDto.class);

        // Send first message
        MvcResult firstAsync = mockMvc.perform(post("/api/chat/messages")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.TEXT_EVENT_STREAM)
                .content("{\"conversationId\":\"" + convDto.id() + "\",\"text\":\"Привет\"}")
                .header("X-User-Id", "test-user"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(firstAsync)).andExpect(status().isOk());

        // Press callback first time
        MvcResult pressAsync = mockMvc.perform(post("/api/chat/messages/callback")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.TEXT_EVENT_STREAM)
                .content("{\"conversationId\":\"" + convDto.id() + "\",\"callback\":\"balance\"}")
                .header("X-User-Id", "test-user"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(pressAsync)).andExpect(status().isOk());

        // Press same callback again - should get 409
        MvcResult result = mockMvc.perform(post("/api/chat/messages/callback")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"conversationId\":\"" + convDto.id() + "\",\"callback\":\"balance\"}")
                .header("X-User-Id", "test-user"))
                .andExpect(status().isConflict())
                .andReturn();

        String response = result.getResponse().getContentAsString();
        var error = objectMapper.readValue(response, ErrorResponse.class);
        assertEquals("BUTTON_ALREADY_PRESSED", error.code());
    }

    @Test
    void linkButtonWrongHostReturns400() throws Exception {
        // Use internal endpoint to create message with invalid link
        MvcResult convResult = mockMvc.perform(post("/api/chat/conversations")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")
                .header("X-User-Id", "test-user"))
                .andExpect(status().isCreated())
                .andReturn();

        String convResponse = convResult.getResponse().getContentAsString();
        var convDto = objectMapper.readValue(convResponse, ConversationDto.class);

        // Try to create assistant message with invalid link host
        String requestJson = """
            {
              "text": "Test",
              "keyboard": [[
                {"id": "badlink", "label": "Bad Link", "kind": "link", "href": "https://evil.com"}
              ]]
            }
            """;

        MvcResult result = mockMvc.perform(post("/api/chat/conversations/" + convDto.id() + "/assistant-messages")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Internal-Token", "test-token")
                .content(requestJson))
                .andExpect(status().isBadRequest())
                .andReturn();

        String response = result.getResponse().getContentAsString();
        var error = objectMapper.readValue(response, ErrorResponse.class);
        assertEquals("VALIDATION_ERROR", error.code());
    }

    @Test
    void getMessages() throws Exception {
        // Create conversation
        MvcResult convResult = mockMvc.perform(post("/api/chat/conversations")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")
                .header("X-User-Id", "test-user"))
                .andExpect(status().isCreated())
                .andReturn();

        String convResponse = convResult.getResponse().getContentAsString();
        var convDto = objectMapper.readValue(convResponse, ConversationDto.class);

        // Send a message
        MvcResult messageAsync = mockMvc.perform(post("/api/chat/messages")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.TEXT_EVENT_STREAM)
                .content("{\"conversationId\":\"" + convDto.id() + "\",\"text\":\"Привет\"}")
                .header("X-User-Id", "test-user"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(messageAsync)).andExpect(status().isOk());

        // Get messages
        MvcResult result = mockMvc.perform(get("/api/chat/conversations/" + convDto.id() + "/messages")
                .header("X-User-Id", "test-user"))
                .andExpect(status().isOk())
                .andReturn();

        String response = result.getResponse().getContentAsString();
        var messages = objectMapper.readValue(response, MessageDto[].class);
        
        assertEquals(2, messages.length); // user + assistant
        assertEquals(Role.USER, messages[0].role());
        assertEquals(Role.ASSISTANT, messages[1].role());
    }

    @Test
    void healthEndpoint() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/chat/health"))
                .andExpect(status().isOk())
                .andReturn();

        String response = result.getResponse().getContentAsString();
        assertTrue(response.contains("status"));
        assertTrue(response.contains("ok"));
    }

    // Helper DTO for conversation creation response
    public record ConversationDto(UUID id, String title, java.time.Instant createdAt, java.time.Instant updatedAt) {}
}