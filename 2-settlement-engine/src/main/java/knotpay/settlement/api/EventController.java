package knotpay.settlement.api;

import java.util.List;
import java.util.UUID;
import knotpay.settlement.application.EventDispatcher;
import knotpay.settlement.persistence.EventDeliveryRecord;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Outbox events, dead letters and replay. */
@RestController
@RequestMapping(path = "/api/v1", produces = MediaType.APPLICATION_JSON_VALUE)
public class EventController {

    static final int LIST_LIMIT = 100;

    private final EventDispatcher dispatcher;

    public EventController(EventDispatcher dispatcher) {
        this.dispatcher = dispatcher;
    }

    @GetMapping("/simulated-transactions/{id}/events")
    public List<EventDeliveryRecord> eventsOf(@PathVariable UUID id) {
        return dispatcher.deliveriesOf(id);
    }

    /** At most {@value #LIST_LIMIT} entries, oldest first. The operations summary has the full count. */
    @GetMapping("/events/dead-letters")
    public List<EventDeliveryRecord> deadLetters() {
        return dispatcher.deadLetters(LIST_LIMIT);
    }

    @PostMapping("/events/{eventId}/replay")
    public EventDeliveryRecord replay(@PathVariable UUID eventId) {
        return dispatcher.replay(eventId);
    }
}
