package com.chatflow;

import com.chatflow.config.ChatFlowProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(ChatFlowProperties.class)
public class ChatFlowApplication {

    public static void main(String[] args) {
        SpringApplication.run(ChatFlowApplication.class, args);
    }
}
