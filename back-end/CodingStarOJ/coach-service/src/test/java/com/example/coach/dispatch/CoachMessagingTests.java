package com.example.coach.dispatch;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class CoachMessagingTests {
    @Test
    void publishesThroughTheBoundExchangeWithOnlyTheTaskId() {
        var broker = mock(RabbitTemplate.class);
        var dispatch = mock(CoachDispatch.class);
        var messaging = new CoachMessaging(broker, dispatch);
        var binding = messaging.coachBinding(messaging.coachQueue(), messaging.coachExchange());
        assertThat(binding.getExchange()).isEqualTo("codingstar.coach.v1");
        assertThat(binding.getDestination()).isEqualTo("codingstar.coach.v1");
        String id = UUID.randomUUID().toString();
        when(dispatch.pending()).thenReturn(List.of(id));
        doAnswer(call -> {
            Message message = call.getArgument(2);
            assertThat(message.getBody()).isEqualTo(id.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            CorrelationData confirmation = call.getArgument(3);
            confirmation.getFuture().complete(new CorrelationData.Confirm(true, null));
            return null;
        }).when(broker).send(eq(binding.getExchange()), eq(binding.getRoutingKey()), any(Message.class), any(CorrelationData.class));
        messaging.publish();
        verify(dispatch).confirmed(id);
    }
}
