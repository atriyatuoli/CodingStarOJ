package com.example.submission.dispatch;

import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.example.common.properties.JudgeProperties;
import com.example.pojo.enums.JudgeTaskState;
import com.example.submission.leaderboard.LeaderboardEventStore;
import com.example.submission.mapper.JudgeTaskMapper;
import com.example.submission.mapper.SubmissionMapper;
import com.example.submission.service.SubmissionEvaluationChanges;
import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Envelope;
import com.rabbitmq.client.GetResponse;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.ChannelCallback;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/** Exercise the real dispatch SQL and transactions with a controlled AMQP channel. */
class JudgeDispatchRelayTests {
    private final JudgeDispatchProperties properties = new JudgeDispatchProperties();
    private final RabbitTemplate rabbit = mock(RabbitTemplate.class);
    private final Channel channel = mock(Channel.class);
    private final JsonMapper json = new JsonMapper();
    private final String taskId = UUID.randomUUID().toString();
    private final JudgeDispatchMessage message = new JudgeDispatchMessage(1, taskId, 101, 3);
    private Connection keepAlive;
    private JdbcTemplate db;
    private JudgeTaskMapper tasks;
    private SubmissionDispatchStore store;

    @BeforeEach
    void setUp() throws Exception {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL");
        keepAlive = source.getConnection();
        new ResourceDatabasePopulator(new ClassPathResource("owned-schema.sql")).execute(source);
        db = new JdbcTemplate(source);
        db.update("""
                INSERT INTO oj_submission(id,user_id,problem_id,problem_key,language,source_code,status,verdict,
                    rejudge_round,created_at)
                VALUES (101,11,7,'a-plus-b','CPP17','fixture-source','WAITING_DISPATCH','PENDING',3,CURRENT_TIMESTAMP)
                """);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(source);
        factory.setMapperLocations(new ClassPathResource("mapper/JudgeTaskMapper.xml"),
                new ClassPathResource("mapper/SubmissionMapper.xml"));
        var session = new SqlSessionTemplate(factory.getObject());
        tasks = session.getMapper(JudgeTaskMapper.class);
        tasks.insertPending(taskId, 101L, 3);
        properties.setBatchSize(1);
        properties.setConfirmTimeoutMs(100);
        store = new SubmissionDispatchStore(session.getMapper(SubmissionMapper.class), tasks, new JudgeProperties(),
                properties, new TransactionTemplate(new DataSourceTransactionManager(source)),
                mock(SubmissionEvaluationChanges.class), mock(LeaderboardEventStore.class));
        doAnswer(call -> call.<ChannelCallback<Boolean>>getArgument(0).doInRabbit(channel))
                .when(rabbit).execute(org.mockito.ArgumentMatchers.<ChannelCallback<Boolean>>any());
    }

    @AfterEach
    void releaseDatabase() throws SQLException {
        if (keepAlive != null) keepAlive.close();
    }

    private JudgeDispatchRelay relay() {
        return new JudgeDispatchRelay(tasks, store, rabbit, json, properties);
    }

    private GetResponse delivery(long tag, byte[] body) {
        return new GetResponse(new Envelope(tag, tag > 1, properties.getExchange(), "judge"),
                new AMQP.BasicProperties.Builder().build(), body, 0);
    }

    private void assertCommitted(String submission, JudgeTaskState state) {
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        assertThat(db.queryForObject("SELECT status FROM oj_submission WHERE id=101", String.class)).isEqualTo(submission);
        assertThat(tasks.selectById(taskId).getState()).isEqualTo(state);
    }

    @Test
    void lostAckAfterCommitCannotResetAnAlreadyRunningTask() throws Exception {
        byte[] body = json.writeValueAsBytes(message);
        when(channel.basicGet(properties.getQueue(), false)).thenReturn(delivery(1, body), delivery(2, body));
        doAnswer(call -> {
            assertCommitted("QUEUED", JudgeTaskState.READY);
            throw new AmqpException("Lost ACK");
        }).when(channel).basicAck(1, false);
        relay().consume();
        verify(channel).basicAck(1, false);
        var received = tasks.selectById(taskId).getReceivedAt();
        assertThat(received).isNotNull();
        db.update("UPDATE oj_judge_task SET state='RUNNING', execution_attempts=1 WHERE id=?", taskId);
        db.update("UPDATE oj_submission SET status='RUNNING' WHERE id=101");
        relay().consume();
        verify(channel).basicAck(2, false);
        verify(channel, never()).basicNack(anyLong(), anyBoolean(), anyBoolean());
        assertCommitted("RUNNING", JudgeTaskState.RUNNING);
        assertThat(tasks.selectById(taskId).getReceivedAt()).isEqualTo(received);
        assertThat(tasks.selectById(taskId).getExecutionAttempts()).isOne();
    }

    @Test
    void failedTaskUpdateRollsBackPublicProgressBeforeRequeueAndRedeliverySucceeds() throws Exception {
        byte[] body = json.writeValueAsBytes(message);
        when(channel.basicGet(properties.getQueue(), false)).thenReturn(delivery(1, body), delivery(2, body));
        db.execute("ALTER TABLE oj_judge_task ADD CONSTRAINT reject_ready CHECK (state <> 'READY')");
        doAnswer(call -> {
            assertCommitted("WAITING_DISPATCH", JudgeTaskState.WAITING_DISPATCH);
            return null;
        }).when(channel).basicNack(1, false, true);
        relay().consume();
        verify(channel).basicNack(1, false, true);
        verify(channel, never()).basicAck(anyLong(), anyBoolean());
        assertThat(tasks.selectById(taskId).getReceivedAt()).isNull();
        db.execute("ALTER TABLE oj_judge_task DROP CONSTRAINT reject_ready");
        relay().consume();
        verify(channel).basicAck(2, false);
        assertCommitted("QUEUED", JudgeTaskState.READY);
    }

    @Test
    void malformedPayloadAndWrongRoundAreRejectedWithoutRequeue() throws Exception {
        var wrongRound = new JudgeDispatchMessage(1, taskId, 101, 4);
        when(channel.basicGet(properties.getQueue(), false))
                .thenReturn(delivery(1, new byte[0]), delivery(2, json.writeValueAsBytes(wrongRound)));
        var relay = relay();
        relay.consume();
        relay.consume();
        verify(channel).basicReject(1, false);
        verify(channel).basicReject(2, false);
        verify(channel, never()).basicAck(anyLong(), anyBoolean());
        verify(channel, never()).basicNack(anyLong(), anyBoolean(), anyBoolean());
        assertCommitted("WAITING_DISPATCH", JudgeTaskState.WAITING_DISPATCH);
    }

    @ParameterizedTest
    @ValueSource(strings = {"BROKER_UNAVAILABLE", "BROKER_NACK", "UNROUTABLE", "CONFIRM_TIMEOUT"})
    void failedPublishRetainsTheSameTaskAndDoesNotSpendAnExecutionAttempt(String failure) {
        var attempts = new ArrayList<CorrelationData>();
        doAnswer(call -> {
            Message outgoing = call.getArgument(2);
            var headers = outgoing.getMessageProperties();
            assertThat(headers.getDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
            assertThat(headers.getMessageId()).isEqualTo(taskId);
            assertThat(JudgeDispatchMessage.decode(json, outgoing.getBody())).isEqualTo(message);
            CorrelationData confirmation = call.getArgument(3);
            attempts.add(confirmation);
            if (attempts.size() == 1) {
                if ("BROKER_UNAVAILABLE".equals(failure)) throw new AmqpException("offline");
                if ("CONFIRM_TIMEOUT".equals(failure)) return null;
                if ("UNROUTABLE".equals(failure)) {
                    confirmation.setReturned(new ReturnedMessage(outgoing, 312, "NO_ROUTE", properties.getExchange(), "judge"));
                }
            }
            boolean ack = attempts.size() > 1 || !"BROKER_NACK".equals(failure);
            confirmation.getFuture().complete(new CorrelationData.Confirm(ack, null));
            return null;
        }).when(rabbit).send(eq(properties.getExchange()), eq("judge"), any(Message.class), any(CorrelationData.class));

        relay().publish();
        var pending = tasks.selectById(taskId);
        assertThat(pending.getLastDispatchError()).isEqualTo(failure);
        assertThat(pending.getNextDispatchAt()).isAfter(pending.getUpdatedAt());
        assertThat(pending.getDispatchOwner()).isNull();
        assertThat(pending.getDispatchLeaseUntil()).isNull();
        assertThat(pending.getDispatchAttempts()).isOne();
        assertThat(pending.getPublishedAt()).isNull();
        assertThat(pending.getExecutionAttempts()).isZero();
        if ("CONFIRM_TIMEOUT".equals(failure)) {
            attempts.getFirst().getFuture().complete(new CorrelationData.Confirm(true, null));
        }
        relay().publish();
        assertThat(attempts).hasSize(1);
        db.update("UPDATE oj_judge_task SET next_dispatch_at=CURRENT_TIMESTAMP WHERE id=?", taskId);
        relay().publish();
        assertThat(attempts).hasSize(2);
        assertThat(attempts.getFirst().getId()).isNotEqualTo(attempts.getLast().getId());
        var confirmed = tasks.selectById(taskId);
        assertThat(confirmed.getPublishedAt()).isNotNull();
        assertThat(confirmed.getLastDispatchError()).isNull();
        assertThat(confirmed.getDispatchAttempts()).isEqualTo(2);
        assertThat(confirmed.getExecutionAttempts()).isZero();
        assertCommitted("WAITING_DISPATCH", JudgeTaskState.WAITING_DISPATCH);
    }
}
