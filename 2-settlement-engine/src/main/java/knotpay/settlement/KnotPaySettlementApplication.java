package knotpay.settlement;

import knotpay.settlement.application.EventDeliveryProperties;
import knotpay.settlement.application.ReconciliationProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * KnotPay simulated settlement engine.
 *
 * <p>Research software for studying transactional correctness. It does not accept real
 * payments, connect to banking rails, process card data or Pix, or move real funds.
 */
@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties({ReconciliationProperties.class, EventDeliveryProperties.class})
public class KnotPaySettlementApplication {

    public static void main(String[] args) {
        SpringApplication.run(KnotPaySettlementApplication.class, args);
    }
}
