package com.example.submission.dispatch;

import com.example.pojo.entity.JudgeTaskEntity;
import com.example.submission.mapper.JudgeTaskMapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Bounded short-message publisher/consumer. Execution never holds an AMQP delivery open. */
@Component
@RequiredArgsConstructor
public class JudgeDispatchRelay {
    private static final Logger log = LoggerFactory.getLogger(JudgeDispatchRelay.class);
    private final JudgeTaskMapper tasks;
    private final SubmissionDispatchStore store;
    private final RabbitTemplate rabbit;
    private final ObjectMapper json;
    private final JudgeDispatchProperties properties;
    private long publishNotBefore;
    private long consumeNotBefore;

    @Scheduled(fixedDelayString = "${judge.dispatch.poll-ms:1000}", scheduler = "judgeDispatchScheduler")
    public void publish() {
        if (!properties.isPublisherEnabled() || System.nanoTime() < publishNotBefore) return;
        try {
            for (JudgeTaskEntity task : tasks.dueDispatch(properties.getBatchSize())) {
                String owner = UUID.randomUUID().toString();
                if (tasks.claimDispatch(task.getId(), owner, properties.getPublishLeaseMs()) != 1) continue;
                task = tasks.selectById(task.getId());
                String error = publishMessage(task);
                if (error == null) {
                    tasks.confirmDispatch(task.getId(), owner);
                } else {
                    long delay = backoff(task.getDispatchAttempts());
                    tasks.retryDispatch(task.getId(), owner, delay, error);
                    publishNotBefore = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(delay);
                    log.warn("Judge dispatch pending: task={}, round={}, reason={}", task.getId(), task.getEvaluationRound(), error);
                    break;
                }
            }
        } catch (RuntimeException ex) {
            // A crash/DB failure leaves the leased Outbox row available after expiry.
            publishNotBefore = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(properties.getRetryInitialMs());
            log.warn("Judge dispatch scan deferred; persistent records remain pending");
        }
    }

    private String publishMessage(JudgeTaskEntity task) {
        CorrelationData confirmation = new CorrelationData(UUID.randomUUID().toString());
        var payload = new JudgeDispatchMessage(1, task.getId(), task.getSubmissionId(), task.getEvaluationRound());
        Message message = MessageBuilder.withBody(json.writeValueAsBytes(payload))
                .setContentType("application/json").setContentEncoding("UTF-8")
                .setDeliveryMode(MessageDeliveryMode.PERSISTENT).setMessageId(task.getId()).build();
        try {
            rabbit.send(properties.getExchange(), "judge", message, confirmation);
            var confirm = confirmation.getFuture().get(properties.getConfirmTimeoutMs(), TimeUnit.MILLISECONDS);
            if (confirmation.getReturned() != null) return "UNROUTABLE";
            return confirm.isAck() ? null : "BROKER_NACK";
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return "PUBLISH_INTERRUPTED";
        } catch (java.util.concurrent.TimeoutException ex) {
            return "CONFIRM_TIMEOUT";
        } catch (Exception ex) {
            return "BROKER_UNAVAILABLE";
        }
    }

    private long backoff(int attempts) {
        return Math.min(properties.getRetryMaxMs(), properties.getRetryInitialMs() * (1L << Math.min(10, Math.max(0, attempts - 1))));
    }

    @Scheduled(fixedDelayString = "${judge.dispatch.poll-ms:1000}", scheduler = "judgeDispatchScheduler")
    public void consume() {
        if (!properties.isConsumerEnabled() || System.nanoTime() < consumeNotBefore) return;
        try {
            for (int i = 0; i < properties.getBatchSize(); i++) {
                Boolean received = rabbit.execute(channel -> {
                    var delivery = channel.basicGet(properties.getQueue(), false);
                    if (delivery == null) return false;
                    long tag = delivery.getEnvelope().getDeliveryTag();
                    try {
                        store.receive(JudgeDispatchMessage.decode(json, delivery.getBody()));
                    } catch (IllegalArgumentException ex) {
                        channel.basicReject(tag, false);
                        log.warn("Rejected invalid judge dispatch message");
                        return true;
                    } catch (RuntimeException ex) {
                        channel.basicNack(tag, false, true);
                        throw ex;
                    }
                    // Transaction committed. If the ACK is lost, redelivery is a durable no-op.
                    channel.basicAck(tag, false);
                    return true;
                });
                if (!Boolean.TRUE.equals(received)) break;
            }
        } catch (RuntimeException ex) {
            consumeNotBefore = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(properties.getRetryInitialMs());
            log.warn("Judge message handoff deferred; unacknowledged messages remain recoverable");
        }
    }
}
