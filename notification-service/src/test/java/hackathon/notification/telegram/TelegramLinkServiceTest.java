package hackathon.notification.telegram;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TelegramLinkServiceTest {

    private final TelegramLinkService service = new TelegramLinkService();

    @Test
    void linkStoresChatIdByUserId() {
        service.link(2000000030L, "100200300");

        assertEquals(Optional.of("100200300"), service.resolveChatId(2000000030L));
    }

    @Test
    void relinkFromNewChatOverwritesOldOne() {
        service.link(2000000030L, "100200300");
        service.link(2000000030L, "999888777");

        assertEquals(Optional.of("999888777"), service.resolveChatId(2000000030L));
    }

    @Test
    void unknownUserResolvesToEmpty() {
        assertTrue(service.resolveChatId(2000000030L).isEmpty());
    }

    @Test
    void differentUsersKeepTheirOwnChats() {
        service.link(2000000030L, "111");
        service.link(2000000031L, "222");

        assertEquals(Optional.of("111"), service.resolveChatId(2000000030L));
        assertEquals(Optional.of("222"), service.resolveChatId(2000000031L));
    }
}
