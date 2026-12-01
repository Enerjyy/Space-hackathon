package hackathon.notification.config;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * CORS для интеграции с PWA: браузерный JS может звать /api/v1/notify напрямую
 * (если PWA работает через свой бэкенд — CORS не нужен, но пусть будет).
 */
@SpringBootTest
@AutoConfigureMockMvc
class NotificationCorsTest {

    private static final String VALID_BODY = """
            { "eventType": "CUSTOM", "payload": { "text": "проверка CORS" } }
            """;

    @Autowired
    private MockMvc mockMvc;

    @Test
    void notifyResponseCarriesCorsHeaderForBrowserOrigin() throws Exception {
        mockMvc.perform(post("/api/v1/notify")
                        .header("Origin", "http://localhost:3000")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_BODY))
                .andExpect(status().isAccepted())
                .andExpect(header().exists("Access-Control-Allow-Origin"));
    }

    @Test
    void preflightOptionsIsAllowed() throws Exception {
        mockMvc.perform(options("/api/v1/notify")
                        .header("Origin", "http://localhost:3000")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isOk())
                .andExpect(header().exists("Access-Control-Allow-Origin"));
    }
}
