package com.aiassistant;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;

@Slf4j
@SpringBootApplication
public class AiAssistantApplication {

    public static void main(String[] args) {
        SpringApplication.run(AiAssistantApplication.class, args);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        log.info("""
                
                ╔══════════════════════════════════════╗
                ║           Kayi 已启动                 ║
                ╠══════════════════════════════════════╣
                ║  API:  http://localhost:8080/api/chat ║
                ║  文档: http://localhost:8080/api/health║
                ║  访问: http://localhost:8080/index.html║
                ╚══════════════════════════════════════╝
                """);
    }
}
