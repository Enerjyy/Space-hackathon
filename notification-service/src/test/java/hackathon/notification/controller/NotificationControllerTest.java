package hackathon.notification.controller;

import hackathon.notification.dto.NotificationReport;
import hackathon.notification.dto.SendResult;
import hackathon.notification.service.NotificationDispatcher;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(NotificationController.class)
class NotificationControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private NotificationDispatcher dispatcher;

    @Test
    void validRequestReturns202WithReport() throws Exception {
        when(dispatcher.notify(any())).thenReturn(new NotificationReport(
                "🔔 Уведомление.",
                List.of(new SendResult("telegram", true, null))));

        String body = """
                {
                  "clientId": 2000000030,
                  "eventType": "CUSTOM",
                  "payload": { "text": "проверка" }
                }
                """;
        mockMvc.perform(post("/api/v1/notify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.text").value("🔔 Уведомление."))
                .andExpect(jsonPath("$.results[0].channel").value("telegram"))
                .andExpect(jsonPath("$.results[0].success").value(true));
    }

    @Test
    void missingEventTypeReturns400() throws Exception {
        String body = """
                {
                  "clientId": 2000000030
                }
                """;
        mockMvc.perform(post("/api/v1/notify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest());
    }

    @Test
    void malformedJsonReturns400() throws Exception {
        String body = "{ не json";
        mockMvc.perform(post("/api/v1/notify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest());
    }
}
