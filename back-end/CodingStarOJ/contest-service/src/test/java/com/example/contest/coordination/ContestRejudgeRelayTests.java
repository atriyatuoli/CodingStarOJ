package com.example.contest.coordination;

import com.example.common.submission.SubmissionCommandsDirectory;
import com.example.pojo.enums.ContestScoringMode;
import com.example.pojo.submission.RejudgeReceipt;
import com.example.pojo.submission.RejudgeTerminalCommand;
import com.example.contest.mapper.ContestRejudgeOutboxMapper;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** A database boundary and a fake external command owner observe actual delivery ordering. */
class ContestRejudgeRelayTests {
    @Test
    void aBackedOffOlderChangeCannotBeOvertakenAndStateWatermarksRemainObservable() throws Exception {
        var source=new JdbcDataSource();
        source.setURL("jdbc:h2:mem:rejudge-order-"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1");
        var db=new JdbcTemplate(source);
        db.execute("""
                CREATE TABLE oj_contest_rejudge_outbox (
                  id VARCHAR(36) PRIMARY KEY, sequence_id BIGINT AUTO_INCREMENT UNIQUE,
                  contest_id BIGINT NOT NULL, problem_id BIGINT NOT NULL, payload_json TEXT NOT NULL,
                  attempts INT DEFAULT 0, next_attempt_at TIMESTAMP NOT NULL, lease_owner VARCHAR(36),
                  lease_until TIMESTAMP, completed_at TIMESTAMP, last_error VARCHAR(64),created_at TIMESTAMP NOT NULL)
                """);
        var configuration=new org.apache.ibatis.session.Configuration();
        configuration.setMapUnderscoreToCamelCase(true);
        var factory=new SqlSessionFactoryBean(); factory.setDataSource(source); factory.setConfiguration(configuration);
        factory.setMapperLocations(new ClassPathResource("mapper/ContestRejudgeOutboxMapper.xml"));
        var mapper=new SqlSessionTemplate(factory.getObject()).getMapper(ContestRejudgeOutboxMapper.class);
        var json=JsonMapper.builderWithJackson2Defaults().build();
        String first=UUID.randomUUID().toString(),second=UUID.randomUUID().toString();
        mapper.insert(first,3L,7L,"{}");
        mapper.payload(first,json.writeValueAsString(new RejudgeTerminalCommand(first,3L,7L,"a".repeat(64),ContestScoringMode.ICPC,100,mapper.sequence(first))));
        mapper.insert(second,3L,7L,"{}");
        mapper.payload(second,json.writeValueAsString(new RejudgeTerminalCommand(second,3L,7L,"b".repeat(64),ContestScoringMode.ICPC,100,mapper.sequence(second))));
        db.update("UPDATE oj_contest_rejudge_outbox SET next_attempt_at=TIMESTAMPADD(SECOND,60,CURRENT_TIMESTAMP) WHERE id=?",first);
        List<String> delivered=new ArrayList<>();
        SubmissionCommandsDirectory owner=command -> {
            delivered.add(command.requestId()); return new RejudgeReceipt(command.requestId(),RejudgeReceipt.Outcome.APPLIED);
        };
        var relay=new ContestRejudgeRelay(mapper,owner,json);
        relay.publish(); assertThat(delivered).isEmpty();
        db.update("UPDATE oj_contest_rejudge_outbox SET next_attempt_at=CURRENT_TIMESTAMP WHERE id=?",first);
        relay.publish(); assertThat(delivered).containsExactly(first);
        var state=mapper.states(3L,List.of(7L)).getFirst();
        assertThat(state.issued()).isEqualTo(2); assertThat(state.pending()).isEqualTo(1);
        relay.publish(); assertThat(delivered).containsExactly(first,second);
        assertThat(mapper.states(3L,List.of(7L)).getFirst().pending()).isZero();
    }
}
