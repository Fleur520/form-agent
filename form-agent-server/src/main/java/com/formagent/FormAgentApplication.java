package com.formagent;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@org.springframework.scheduling.annotation.EnableScheduling
@SpringBootApplication
public class FormAgentApplication {
    public static void main(String[] args) {
        SpringApplication.run(FormAgentApplication.class, args);
    }
}
