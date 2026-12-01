package hackathon.notification.channel;

import hackathon.notification.config.NotificationProperties;
import hackathon.notification.dto.NotificationRequest;
import hackathon.notification.dto.SendResult;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SmsChannelTest {

    private final SmsChannel channel = new SmsChannel(new NotificationProperties());

    @Test
    void nameIsSmsStub() {
        assertEquals("sms-stub", channel.name());
    }

    @Test
    void sendReturnsSuccess() {
        NotificationRequest request = new NotificationRequest(
                2000000030L, hackathon.notification.dto.EventType.CUSTOM,
                null, "375291112233", Map.of("text", "тест"));
        SendResult result = channel.send("текст сообщения", request);
        assertEquals("sms-stub", result.channel());
        assertTrue(result.success());
        assertNull(result.error());
    }
}
