package com.enerjy.bankService.chat;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Собирает все каналы (сейчас один — Telegram) и запускает приём сообщений,
 * передавая им слушателя (сейчас — эхо-обработчик).
 * Новый канал = новый бин ChatChannel, этот класс ничего менять не требует.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChatBotRunner implements ApplicationRunner, DisposableBean {

    private final List<ChatChannel> channels;
    private final MessageListener listener;

    @Override
    public void run(ApplicationArguments args) {
        for (ChatChannel channel : channels) {
            log.info("Запуск канала чата: {}", channel.name());
            channel.start(listener);
        }
    }

    @Override
    public void destroy() {
        for (ChatChannel channel : channels) {
            channel.stop();
        }
    }
}
