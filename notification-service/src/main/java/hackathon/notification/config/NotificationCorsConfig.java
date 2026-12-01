package hackathon.notification.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * CORS для интеграции с PWA: браузерный JavaScript может вызывать
 * POST /api/v1/notify напрямую с другого origin.
 *
 * Разрешённые origin задаются в application.yml (notification.cors.allowed-origins).
 * Если PWA ходит через свой бэкенд — CORS не используется, но не мешает.
 */
@Configuration
public class NotificationCorsConfig implements WebMvcConfigurer {

    private final NotificationProperties properties;

    public NotificationCorsConfig(NotificationProperties properties) {
        this.properties = properties;
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/api/v1/**")
                .allowedOrigins(properties.getCors().getAllowedOrigins().toArray(String[]::new))
                .allowedMethods("POST", "OPTIONS");
    }
}
