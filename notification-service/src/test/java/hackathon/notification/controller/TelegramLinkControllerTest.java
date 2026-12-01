package hackathon.notification.controller;

import hackathon.notification.config.NotificationProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class TelegramLinkControllerTest {

    private MockMvc mockMvc;
    private NotificationProperties properties;

    @BeforeEach
    void setUp() {
        properties = new NotificationProperties();
        mockMvc = MockMvcBuilders.standaloneSetup(new TelegramLinkController(properties)).build();
    }

    @Test
    void linkReturnsDeepLinkForUser() throws Exception {
        properties.getTelegram().setBotUsername("HackathonNotifBot");

        mockMvc.perform(get("/api/v1/telegram/link").param("userId", "2000000030")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.link").value("https://t.me/HackathonNotifBot?start=2000000030"));
    }

    @Test
    void missingUserIdReturns400() throws Exception {
        properties.getTelegram().setBotUsername("HackathonNotifBot");

        mockMvc.perform(get("/api/v1/telegram/link"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void missingBotUsernameReturns400WithHint() throws Exception {
        properties.getTelegram().setBotUsername("");

        mockMvc.perform(get("/api/v1/telegram/link").param("userId", "2000000030"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        "не задан notification.telegram.bot-username в конфигурации"));
    }
}
