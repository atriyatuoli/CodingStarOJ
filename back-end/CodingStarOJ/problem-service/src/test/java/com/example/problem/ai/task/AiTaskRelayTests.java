package com.example.problem.ai.task;

import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.example.common.properties.AiGenerationProperties;
import com.example.problem.mapper.AiGenerationLogMapper;
import com.example.problem.mapper.AiTaskMapper;
import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Envelope;
import com.rabbitmq.client.GetResponse;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.ChannelCallback;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/** Real task transactions and Mapper XML with a controlled AMQP channel. */
class AiTaskRelayTests {
    private static final AiTaskMessage TASK = new AiTaskMessage(1, "apg_relay", "PROBLEM");
    private final JsonMapper json = new JsonMapper();
    private final AiTaskProperties properties = new AiTaskProperties();
    private final RabbitTemplate rabbit = mock(RabbitTemplate.class);
    private final Channel channel = mock(Channel.class);
    private Connection database;
    private JdbcTemplate jdbc;
    private AiTaskStore tasks;

    @BeforeEach
    void setUp() throws Exception {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL");
        database = source.getConnection();
        new ResourceDatabasePopulator(new ClassPathResource("problem-test-schema.sql"),
                new ClassPathResource("ai-task-schema.sql")).execute(source);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(source);
        factory.setMapperLocations(new ClassPathResource("mapper/AiTaskMapper.xml"),
                new ClassPathResource("mapper/AiGenerationLogMapper.xml"));
        var session = new SqlSessionTemplate(factory.getObject());
        tasks = new AiTaskStore(session.getMapper(AiTaskMapper.class), session.getMapper(AiGenerationLogMapper.class),
                new AiGenerationProperties(), properties, new DataSourceTransactionManager(source), json);
        jdbc = new JdbcTemplate(source);
        jdbc.update("""
                INSERT INTO oj_ai_problem_generation(id,user_id,status,stage,topic_hint,difficulty,
                    target_languages,requested_test_count,request_hash,created_at)
                VALUES (?,11,'WAITING_DISPATCH','WAITING_DISPATCH','private prompt','MEDIUM','CPP17',8,'hash',NOW())
                """, TASK.generationId());
        tasks.accept(TASK.generationId(), TASK.kind());
        when(rabbit.execute(any())).thenAnswer(invocation -> {
            ChannelCallback<?> callback = invocation.getArgument(0);
            return callback.doInRabbit(channel);
        });
    }

    @AfterEach
    void close() throws Exception {
        if (database != null) database.close();
    }

    private AiTaskRelay relay() {
        return new AiTaskRelay(tasks, rabbit, json, properties);
    }

    private GetResponse delivery(long tag, byte[] body) {
        return new GetResponse(new Envelope(tag, false, properties.getExchange(), "ai"),
                new AMQP.BasicProperties.Builder().build(), body, 0);
    }

    private void assertState(String state, String status) {
        assertThat(jdbc.queryForObject("SELECT state FROM oj_ai_task WHERE id=?", String.class, TASK.generationId()))
                .isEqualTo(state);
        assertThat(jdbc.queryForObject("SELECT status FROM oj_ai_problem_generation WHERE id=?", String.class,
                TASK.generationId())).isEqualTo(status);
    }

    @Test
    void acknowledgesOnlyAfterCommitAndDoesNotResetAnAlreadyClaimedTask() throws Exception {
        byte[] payload = json.writeValueAsBytes(TASK);
        when(channel.basicGet(properties.getQueue(), false)).thenReturn(delivery(41, payload), null,
                delivery(42, payload), null);
        doAnswer(ack -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertState("READY", "QUEUED");
            return null;
        }).when(channel).basicAck(41, false);
        var relay = relay();
        relay.consume();
        verify(channel).basicAck(41, false);
        assertThat(tasks.claim(TASK.generationId())).isNotNull();
        relay.consume();
        verify(channel).basicAck(42, false);
        assertState("CLAIMED", "GENERATING");
        verify(channel, never()).basicNack(anyLong(), anyBoolean(), anyBoolean());
        verify(channel, never()).basicReject(anyLong(), anyBoolean());
    }

    @Test
    void rejectsMalformedAndUnknownDeliveriesWithoutRequeueAndStillConsumesTheNextTask() throws Exception {
        var unknown = new AiTaskMessage(1, "apg_missing", "PROBLEM");
        when(channel.basicGet(properties.getQueue(), false)).thenReturn(
                delivery(31, "{invalid".getBytes(StandardCharsets.UTF_8)),
                delivery(32, json.writeValueAsBytes(unknown)), delivery(33, json.writeValueAsBytes(TASK)), null);
        relay().consume();
        var order = inOrder(channel);
        order.verify(channel).basicReject(31, false);
        order.verify(channel).basicReject(32, false);
        order.verify(channel).basicAck(33, false);
        verify(channel, times(1)).basicAck(anyLong(), anyBoolean());
        verify(channel, never()).basicNack(anyLong(), anyBoolean(), anyBoolean());
        assertState("READY", "QUEUED");
    }

    @Test
    void failedBusinessWriteRollsBackTheTaskAndAnotherConsumerCanRetry() throws Exception {
        byte[] payload = json.writeValueAsBytes(TASK);
        when(channel.basicGet(properties.getQueue(), false)).thenReturn(delivery(11, payload), delivery(12, payload), null);
        jdbc.execute("ALTER TABLE oj_ai_problem_generation ADD CONSTRAINT queue_failure CHECK (status <> 'QUEUED')");
        relay().consume();
        verify(channel).basicNack(11, false, true);
        verify(channel, never()).basicAck(anyLong(), anyBoolean());
        verify(channel, never()).basicReject(anyLong(), anyBoolean());
        assertState("WAITING_DISPATCH", "WAITING_DISPATCH");

        jdbc.execute("ALTER TABLE oj_ai_problem_generation DROP CONSTRAINT queue_failure");
        relay().consume();
        verify(channel).basicAck(12, false);
        assertState("READY", "QUEUED");
    }

    @Test
    void brokerConfirmationRecordsOnlyTheHandoffAndSendsNoPrivateData() {
        confirm(true);
        relay().publish();
        assertThat(dispatchState()).isEqualTo("SENT");
        assertState("WAITING_DISPATCH", "WAITING_DISPATCH");
    }

    @Test
    void negativeConfirmationLeavesTheOutboxRetryable() {
        confirm(false);
        relay().publish();
        assertThat(dispatchState()).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT last_error FROM oj_ai_task WHERE id=?", String.class,
                TASK.generationId())).isEqualTo("BROKER_NACK");
        assertThat(tasks.dueDispatch()).isEmpty();
        jdbc.update("UPDATE oj_ai_task SET next_dispatch_at=CURRENT_TIMESTAMP WHERE id=?", TASK.generationId());
        assertThat(tasks.dueDispatch()).containsExactly(new AiTaskStore.Delivery(TASK.generationId(), TASK.kind(), 1));
    }

    private String dispatchState() {
        return jdbc.queryForObject("SELECT dispatch_state FROM oj_ai_task WHERE id=?", String.class, TASK.generationId());
    }

    private void confirm(boolean ack) {
        doAnswer(call -> {
            Message message = call.getArgument(2);
            assertThat(message.getMessageProperties().getDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
            assertThat(message.getMessageProperties().getMessageId()).isEqualTo(TASK.generationId());
            assertThat(AiTaskMessage.decode(json, message.getBody())).isEqualTo(TASK);
            CorrelationData confirmation = call.getArgument(3);
            confirmation.getFuture().complete(new CorrelationData.Confirm(ack, null));
            return null;
        }).when(rabbit).send(eq(properties.getExchange()), eq("ai"), any(Message.class), any(CorrelationData.class));
    }
}
