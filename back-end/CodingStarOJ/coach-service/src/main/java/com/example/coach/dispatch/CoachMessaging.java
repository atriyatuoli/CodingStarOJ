package com.example.coach.dispatch;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Slf4j
@RequiredArgsConstructor
@Configuration(proxyBeanMethods=false)
@ConditionalOnProperty(name="coach.enabled",havingValue="true")
public class CoachMessaging {
    static final String QUEUE = "codingstar.coach.v1";
    static final String EXCHANGE = "codingstar.coach.v1";
    static final String ROUTING_KEY = "coach";
    private final RabbitTemplate rabbit;
    private final CoachDispatch dispatch;

    @Bean Queue coachQueue() {
        return QueueBuilder.durable(QUEUE).maxLength(10000).maxLengthBytes(8*1024*1024)
                .overflow(QueueBuilder.Overflow.rejectPublish).build();
    }

    @Bean DirectExchange coachExchange() {
        return new DirectExchange(EXCHANGE, true, false);
    }

    @Bean Binding coachBinding(Queue coachQueue, DirectExchange coachExchange) {
        return BindingBuilder.bind(coachQueue).to(coachExchange).with(ROUTING_KEY);
    }

    @Scheduled(fixedDelayString="${coach.publish-ms:1000}")
    void publish() {
        for (String task : dispatch.pending()) {
            var message = MessageBuilder.withBody(task.getBytes(StandardCharsets.US_ASCII))
                    .setDeliveryMode(MessageDeliveryMode.PERSISTENT).setMessageId(task).build();
            var confirmation = new CorrelationData(UUID.randomUUID().toString());
            try {
                rabbit.send(EXCHANGE, ROUTING_KEY, message, confirmation);
                if (!confirmation.getFuture().get(3,TimeUnit.SECONDS).isAck() || confirmation.getReturned()!=null) return;
                dispatch.confirmed(task);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception unavailable) {
                log.warn("coach.dispatch deferred task={}",task);
                return;
            }
        }
    }

    @RabbitListener(queues=QUEUE)
    void receive(org.springframework.amqp.core.Message message) {
        var body = message.getBody();
        if (body.length != 36) return;
        String task = new String(body,StandardCharsets.US_ASCII);
        if (task.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) dispatch.received(task);
    }
}
