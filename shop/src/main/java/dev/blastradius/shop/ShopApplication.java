package dev.blastradius.shop;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * The target system for GameDays. One codebase, three roles chosen by Spring profile:
 * {@code checkout} (takes orders, calls payments, writes to Postgres), {@code payments}
 * (approves charges) and {@code loadgen} (keeps steady traffic on checkout).
 */
@SpringBootApplication
@EnableScheduling
public class ShopApplication {

    public static void main(String[] args) {
        SpringApplication.run(ShopApplication.class, args);
    }
}
