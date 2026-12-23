package com.example.contest.leaderboard;

import com.example.common.properties.LeaderboardProperties;
import com.example.contest.mapper.LeaderboardProjectionMapper;
import com.example.pojo.submission.LeaderboardEvents;
import com.example.pojo.submission.SubmissionFacts;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Envelope;
import com.rabbitmq.client.GetResponse;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.ibatis.session.Configuration;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.amqp.rabbit.core.ChannelCallback;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Connection;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Drive the AMQP callback against the real projection transaction and an isolated H2 database. */
class LeaderboardEventConsumerTests {
    private final JsonMapper json = JsonMapper.builderWithJackson2Defaults().build();
    private final LeaderboardProperties properties = new LeaderboardProperties();
    private final RabbitTemplate rabbit = mock(RabbitTemplate.class);
    private final Channel channel = mock(Channel.class);
    private final String epoch = UUID.randomUUID().toString();
    private final String firstId = UUID.randomUUID().toString();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private LeaderboardMessageHandler handler;
    private JdbcTemplate db;
    private Connection keepAlive;

    @BeforeEach
    void setUp() throws Exception {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL");
        keepAlive = source.getConnection();
        db = new JdbcTemplate(source);
        new ResourceDatabasePopulator(new ClassPathResource("leaderboard-projection-schema.sql")).execute(source);
        var config = new Configuration();
        config.setMapUnderscoreToCamelCase(true);
        var factory = new SqlSessionFactoryBean();
        factory.setDataSource(source);
        factory.setConfiguration(config);
        factory.setMapperLocations(new ClassPathResource("mapper/LeaderboardProjectionMapper.xml"));
        var mapper = new SqlSessionTemplate(factory.getObject()).getMapper(LeaderboardProjectionMapper.class);
        var store = new LeaderboardProjectionStore(mapper, new DataSourceTransactionManager(source));
        handler = new LeaderboardMessageHandler(json, store, meters);
        when(rabbit.execute(any())).thenAnswer(call ->
                call.<ChannelCallback<Boolean>>getArgument(0).doInRabbit(channel));
    }

    @AfterEach
    void close() throws Exception {
        meters.close();
        keepAlive.close();
    }

    @Test
    void acknowledgesOnlyCommittedFactsAndRedeliveryDoesNotDuplicateTheInbox() throws Exception {
        byte[] first = event(firstId, 1);
        when(channel.basicGet(properties.getQueue(), false))
                .thenReturn(delivery(11, first), delivery(12, first), null);
        doAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertState(1, "QUEUED");
            return null;
        }).when(channel).basicAck(anyLong(), eq(false));

        consume();

        verify(channel).basicAck(11, false);
        verify(channel).basicAck(12, false);
        verifyOnlyDeliveries(3);
    }

    @Test
    void rejectsMalformedAndConflictingDeliveriesWithoutBlockingTheNextEvent() throws Exception {
        when(channel.basicGet(properties.getQueue(), false)).thenReturn(
                delivery(21, new byte[]{'{'}), delivery(22, event(firstId, 1)),
                delivery(23, event(UUID.randomUUID().toString(), 1)),
                delivery(24, event(UUID.randomUUID().toString(), 2)), null);

        consume();

        verify(channel).basicReject(21, false);
        verify(channel).basicAck(22, false);
        verify(channel).basicReject(23, false);
        verify(channel).basicAck(24, false);
        verifyOnlyDeliveries(5);
        assertState(2, "FINISHED");
    }

    @Test
    void rejectsAnEventIdReusedAtAnotherSequenceAndContinuesWithTheValidReplacement() throws Exception {
        String replacement = UUID.randomUUID().toString();
        when(channel.basicGet(properties.getQueue(), false)).thenReturn(
                delivery(31, event(firstId, 1)), delivery(32, event(firstId, 2)),
                delivery(33, event(replacement, 2)), null);

        consume();

        verify(channel).basicAck(31, false);
        verify(channel).basicReject(32, false);
        verify(channel).basicAck(33, false);
        verifyOnlyDeliveries(4);
        assertState(2, "FINISHED");
        assertThat(db.queryForObject("SELECT event_id FROM oj_leaderboard_inbox WHERE sequence_no=2", String.class))
                .isEqualTo(replacement);
    }

    @Test
    void requeuesAfterRollbackAndCommitsRedeliveryOnceTheDatabaseRecovers() throws Exception {
        db.execute("ALTER TABLE oj_leaderboard_checkpoint ADD CONSTRAINT fail_advance CHECK (applied_sequence=0)");
        byte[] first = event(firstId, 1);
        when(channel.basicGet(properties.getQueue(), false))
                .thenReturn(delivery(41, first), delivery(42, first), null);

        consume();

        verify(channel).basicNack(41, false, true);
        verify(channel, never()).basicAck(anyLong(), anyBoolean());
        assertThat(db.queryForObject("SELECT COUNT(*) FROM oj_leaderboard_inbox", Integer.class)).isZero();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM oj_leaderboard_projection", Integer.class)).isZero();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM oj_leaderboard_checkpoint", Integer.class)).isZero();

        db.execute("ALTER TABLE oj_leaderboard_checkpoint DROP CONSTRAINT fail_advance");
        consume();

        verify(channel).basicAck(42, false);
        verifyOnlyDeliveries(3);
        assertState(1, "QUEUED");
    }

    private void consume() {
        new LeaderboardEventConsumer(rabbit, handler, properties).consume();
    }

    private void verifyOnlyDeliveries(int polls) throws Exception {
        verify(channel, times(polls)).basicGet(properties.getQueue(), false);
        verifyNoMoreInteractions(channel);
    }

    private void assertState(int sequence, String status) {
        assertThat(db.queryForObject("SELECT applied_sequence FROM oj_leaderboard_checkpoint", Integer.class))
                .isEqualTo(sequence);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM oj_leaderboard_inbox", Integer.class)).isEqualTo(sequence);
        assertThat(db.queryForObject("SELECT status FROM oj_leaderboard_projection", String.class)).isEqualTo(status);
    }

    private GetResponse delivery(long tag, byte[] body) {
        return new GetResponse(new Envelope(tag, false, properties.getExchange(), "leaderboard"), null, body, 0);
    }

    private byte[] event(String id, long sequence) {
        boolean pending = sequence == 1;
        var fact = new SubmissionFacts.Summary(101L, 11L, 7L, 3L, pending ? "QUEUED" : "FINISHED",
                pending ? "PENDING" : "ACCEPTED", null, 0L, LocalDateTime.of(2026, 10, 24, 10, 5), pending);
        return json.writeValueAsBytes(new LeaderboardEvents.Event(1, id, 3L, epoch, sequence, fact,
                Instant.parse("2026-10-24T02:06:00Z")));
    }
}
