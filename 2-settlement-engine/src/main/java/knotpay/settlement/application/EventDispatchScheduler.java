package knotpay.settlement.application;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Runs {@link EventDispatcher} periodically. Off unless {@code knotpay.events.dispatch-enabled=true}. */
@Component
@ConditionalOnBooleanProperty("knotpay.events.dispatch-enabled")
public class EventDispatchScheduler {

    private static final Logger log = LoggerFactory.getLogger(EventDispatchScheduler.class);

    private final EventDispatcher dispatcher;

    public EventDispatchScheduler(EventDispatcher dispatcher) {
        this.dispatcher = dispatcher;
    }

    @Scheduled(fixedDelayString = "${knotpay.events.poll-interval:1s}")
    public void dispatch() {
        try {
            dispatcher.dispatchDue();
        } catch (RuntimeException e) {
            // For example the database is down. Leases expire, so the next round continues the work.
            log.error("event dispatch round failed ({})", e.getClass().getSimpleName());
        }
    }
}
