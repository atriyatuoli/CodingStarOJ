package com.example.problem.ai.task;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Publisher confirms plus durable consumer handoff; a broker ACK never acknowledges model execution. */
@Component
@RequiredArgsConstructor
public class AiTaskRelay {
    private static final Logger log = LoggerFactory.getLogger(AiTaskRelay.class);
    private final AiTaskStore tasks;
    private final RabbitTemplate rabbit;
    private final ObjectMapper json;
    private final AiTaskProperties properties;
    private long publishNotBefore;
    private long consumeNotBefore;

    @Scheduled(fixedDelayString = "${ai.dispatch.poll-ms:1000}", scheduler = "aiDispatchScheduler")
    public void publish() {
        if (!properties.isPublisherEnabled() || System.nanoTime() < publishNotBefore) return;
        try {
            for (var delivery : tasks.dueDispatch()) {
                String owner = UUID.randomUUID().toString();
                if (!tasks.claimDispatch(delivery.id(), owner)) continue;
                String error = send(delivery);
                long delay = Math.min(60000, properties.getRetryMs() * (1L << Math.min(10, delivery.attempts())));
                tasks.dispatched(delivery.id(), owner, error, delay);
                if (error != null) {
                    publishNotBefore = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(delay);
                    log.warn("AI dispatch pending: task={}, reason={}", delivery.id(), error);
                    break;
                }
            }
        } catch (RuntimeException unavailable) {
            publishNotBefore = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(properties.getRetryMs());
            log.warn("AI Outbox scan deferred; accepted tasks remain persisted");
        }
    }

    private String send(AiTaskStore.Delivery delivery) {
        var confirmation = new CorrelationData(UUID.randomUUID().toString());
        try {
            var message = MessageBuilder.withBody(json.writeValueAsBytes(new AiTaskMessage(1, delivery.id(), delivery.kind())))
                    .setContentType("application/json").setContentEncoding("UTF-8")
                    .setDeliveryMode(MessageDeliveryMode.PERSISTENT).setMessageId(delivery.id()).build();
            rabbit.send(properties.getExchange(), "ai", message, confirmation);
            var confirm = confirmation.getFuture().get(properties.getConfirmTimeoutMs(), TimeUnit.MILLISECONDS);
            if (confirmation.getReturned() != null) return "UNROUTABLE";
            return confirm.isAck() ? null : "BROKER_NACK";
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return "PUBLISH_INTERRUPTED";
        } catch (java.util.concurrent.TimeoutException timeout) { return "CONFIRM_TIMEOUT";
        } catch (Exception unavailable) { return "BROKER_UNAVAILABLE"; }
    }

    @Scheduled(fixedDelayString = "${ai.dispatch.poll-ms:1000}", scheduler = "aiDispatchScheduler")
    public void consume() {
        if (!properties.isConsumerEnabled() || System.nanoTime() < consumeNotBefore) return;
        try {
            for (int i = 0; i < properties.getBatchSize(); i++) {
                Boolean received = rabbit.execute(channel -> {
                    var delivery = channel.basicGet(properties.getQueue(), false);
                    if (delivery == null) return false;
                    long tag = delivery.getEnvelope().getDeliveryTag();
                    try { tasks.receive(AiTaskMessage.decode(json, delivery.getBody())); }
                    catch (IllegalArgumentException invalid) {
                        channel.basicReject(tag, false);
                        log.warn("Rejected invalid AI dispatch message");
                        return true;
                    } catch (RuntimeException unavailable) {
                        channel.basicNack(tag, false, true);
                        throw unavailable;
                    }
                    channel.basicAck(tag, false);
                    return true;
                });
                if (!Boolean.TRUE.equals(received)) break;
            }
        } catch (RuntimeException unavailable) {
            consumeNotBefore = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(properties.getRetryMs());
            log.warn("AI message handoff deferred; unacknowledged deliveries remain recoverable");
        }
    }
}
