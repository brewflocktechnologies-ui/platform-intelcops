package com.intelcops.txnagent;

import com.intelcops.txnagent.config.AppProperties;
import com.intelcops.txnagent.domain.TransactionDataPort;
import com.intelcops.txnagent.domain.TransactionService;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

import java.time.Clock;

@SpringBootApplication
@EnableConfigurationProperties(AppProperties.class)
public class TxnAgentApplication {
    public static void main(String[] args) {
        SpringApplication.run(TxnAgentApplication.class, args);
    }

    @Bean
    Clock clock() { return Clock.systemUTC(); }

    // Domain classes carry no framework annotations, so they are wired here.
    @Bean
    TransactionService transactionService(TransactionDataPort port, Clock clock) { return new TransactionService(port, clock); }
}
