package com.example.assignment;

import com.example.assignment.client.AssignmentDirectory;
import com.example.assignment.service.AssignmentService;
import com.example.common.auth.SessionIdentity;
import com.example.common.exception.BusinessException;
import com.example.common.web.auth.CurrentUser;
import com.example.common.web.auth.UserIdentityDirectory;
import com.example.pojo.dto.AssignmentEditDTO;
import com.example.pojo.enums.UserRole;
import com.example.pojo.vo.AssignmentProblemVO;
import com.example.pojo.vo.AssignmentStudentVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.session.MapSessionRepository;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:assignments;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa", "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.sql.init.mode=always", "spring.sql.init.schema-locations=classpath:assignment-schema.sql",
        "spring.cloud.nacos.discovery.enabled=false", "spring.cloud.discovery.enabled=false",
        "service.internal.coach-token=fixture-coach", "service.internal.caller-tokens.oj-problem=fixture-problem"
})
@Import(AssignmentApplicationTests.Fixtures.class)
@AutoConfigureMockMvc
class AssignmentApplicationTests {
    private static final Instant NOW = Instant.parse("2026-11-01T00:00:00Z");
    private static final String ADMIN = "/api/admin/coach/assignments";
    private static final String STUDENT = "/api/coach/assignments";
    private static final String INTERNAL = "/internal/assignments/restriction?userId=1&problemId=11";

    @TestConfiguration
    static class Fixtures {
        @Bean
        MapSessionRepository sessionRepository() {
            return new MapSessionRepository(new ConcurrentHashMap<>());
        }

        @Bean @Primary
        Clock testClock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }

    @Autowired MockMvc http;
    @Autowired JdbcTemplate database;
    @Autowired AssignmentService assignments;
    @MockitoBean UserIdentityDirectory users;
    @MockitoBean AssignmentDirectory directory;

    @BeforeEach
    void fixtures() {
        database.update("DELETE FROM oj_coach_assignment");
        database.update("DELETE FROM oj_coach_assignment_audit");
        when(directory.students(anyList())).thenReturn(List.of(new AssignmentDirectory.Student(1, "alice")));
        when(directory.problems(anyList())).thenAnswer(invocation -> {
            List<Long> ids = invocation.getArgument(0);
            return List.of(new AssignmentDirectory.Problem(11, "P011", "Visible"),
                    new AssignmentDirectory.Problem(12, "P012", "Second")).stream()
                    .filter(p -> ids.contains(p.id())).toList();
        });
    }

    private MockHttpSession login(long id, UserRole role) {
        var session = new MockHttpSession();
        SessionIdentity.write(session, id);
        when(users.findIdentity(id)).thenReturn(new CurrentUser(id, "fixture", "", role));
        return session;
    }

    private AssignmentEditDTO edit(String name, Instant start, Instant end, Long... ids) {
        return new AssignmentEditDTO(name, List.of("ALICE", "alice"), List.of(ids), start, end);
    }

    @Test
    void teacherOwnsEditsAndStudentReceivesOnlyPublicExerciseDetails() throws Exception {
        var teacher = login(7, UserRole.TEACHER);
        var stranger = login(8, UserRole.TEACHER);
        var student = login(1, UserRole.STUDENT);
        var other = login(2, UserRole.STUDENT);
        String payload = """
                {"title":"Exercise","usernames":["alice","alice"],"problemIds":[11,11],
                 "startsAt":"2026-11-01T00:00:00Z","endsAt":"2026-11-01T01:00:00Z"}
                """;
        http.perform(get(ADMIN)).andExpect(status().isUnauthorized());
        http.perform(get(STUDENT)).andExpect(status().isUnauthorized());
        http.perform(get(ADMIN).session(student)).andExpect(status().isForbidden());
        http.perform(get(STUDENT).session(teacher)).andExpect(status().isForbidden());
        http.perform(post(ADMIN).session(teacher).contentType("application/json").content(payload))
                .andExpect(status().isForbidden());
        http.perform(post(ADMIN).session(teacher).with(csrf()).contentType("application/json").content(payload))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.usernames.length()").value(1))
                .andExpect(jsonPath("$.data.problemIds.length()").value(1));
        var saved = assignments.list(7).getFirst();
        String path = ADMIN + "/" + saved.id();
        http.perform(get(ADMIN).session(stranger)).andExpect(jsonPath("$.data").isEmpty());
        http.perform(put(path).session(stranger).with(csrf()).contentType("application/json").content(payload))
                .andExpect(status().isNotFound());
        http.perform(delete(path).session(stranger).with(csrf())).andExpect(status().isNotFound());
        http.perform(get(STUDENT).param("userId","1").session(other)).andExpect(jsonPath("$.data").isEmpty());
        http.perform(get(STUDENT).session(student)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1)).andExpect(jsonPath("$.data[0].title").value("Exercise"))
                .andExpect(jsonPath("$.data[0].startsAt").value("2026-11-01T00:00:00Z"))
                .andExpect(jsonPath("$.data[0].endsAt").value("2026-11-01T01:00:00Z"))
                .andExpect(jsonPath("$.data[0].usernames").doesNotExist())
                .andExpect(jsonPath("$.data[0].problemIds").doesNotExist())
                .andExpect(jsonPath("$.data[0].problems[0].id").doesNotExist())
                .andExpect(jsonPath("$.data[0].problems[0].problemKey").value("P011"))
                .andExpect(jsonPath("$.data[0].problems[0].title").value("Visible"));
        http.perform(put(path).session(teacher).with(csrf()).contentType("application/json")
                        .content(payload.replace("Exercise", "Revision")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.title").value("Revision"));
        http.perform(delete(path).session(teacher).with(csrf())).andExpect(status().isOk());
        assertThat(assignments.list(7)).isEmpty();
        assertThat(database.queryForList("SELECT operation FROM oj_coach_assignment_audit ORDER BY id", String.class))
                .containsExactly("CREATE", "UPDATE", "DELETE");
    }

    @Test
    void restrictionIsAnUncachedDecisionForTheCoachOnly() throws Exception {
        http.perform(get(INTERNAL)).andExpect(status().isUnauthorized());
        http.perform(get(INTERNAL).header("X-Internal-Caller", "oj-coach").header("X-Internal-Token", "wrong"))
                .andExpect(status().isUnauthorized());
        http.perform(get(INTERNAL).header("X-Internal-Caller", "oj-problem").header("X-Internal-Token", "fixture-problem"))
                .andExpect(status().isForbidden());
        var request = get(INTERNAL).header("X-Internal-Caller", "oj-coach").header("X-Internal-Token", "fixture-coach");
        var first = assignments.create(7, edit("First", NOW, NOW.plusSeconds(60), 11L));
        var second = assignments.create(8, edit("Second", NOW, NOW.plusSeconds(60), 11L));
        assertThat(assignments.restricted(2, 11)).isFalse();
        assertThat(assignments.restricted(1, 12)).isFalse();
        assignments.delete(7, first.id());
        http.perform(request).andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data").value(true));
        assignments.delete(8, second.id());
        http.perform(request).andExpect(status().isOk()).andExpect(jsonPath("$.data").value(false));
    }

    @Test
    void invalidTargetsAndFailedLinkWritesPreserveTheOriginalAssignmentAndItsAudit() {
        var original = assignments.create(7, edit("Saved", NOW, NOW.plusSeconds(60), 11L));
        assertThat(original.usernames()).containsExactly("alice");
        var invalid = new AssignmentEditDTO("Other", List.of("alice", "unknown"), List.of(11L), NOW, NOW.plusSeconds(60));
        assertThatThrownBy(() -> assignments.update(7, original.id(), invalid))
                .isInstanceOf(BusinessException.class).hasMessageContaining("unknown");
        assertThatThrownBy(() -> assignments.update(7, original.id(), edit("Unknown", NOW, NOW.plusSeconds(60), 13L)))
                .isInstanceOf(BusinessException.class);
        database.execute("ALTER TABLE oj_coach_assignment_problem ADD CONSTRAINT test_reject CHECK (problem_id <> 12)");
        try {
            assertThatThrownBy(() -> assignments.update(7, original.id(), edit("New", NOW, NOW.plusSeconds(60), 12L)))
                    .isInstanceOf(DataIntegrityViolationException.class);
        } finally {
            database.execute("ALTER TABLE oj_coach_assignment_problem DROP CONSTRAINT test_reject");
        }
        assertThat(assignments.list(7)).containsExactly(original);
        assertThat(database.queryForObject("SELECT COUNT(*) FROM oj_coach_assignment_audit", Integer.class)).isOne();
    }

    @Test
    void scheduleChecksStartAndEndBoundariesAndResolvesVisibleProblemsOnce() {
        var ended = assignments.create(7, edit("Review", NOW.minusSeconds(60), NOW, 11L, 12L));
        var active = assignments.create(7, edit("Today", NOW, NOW.plusSeconds(60), 12L));
        assignments.create(7, edit("Future", NOW.plusSeconds(1), NOW.plusSeconds(60), 11L));
        when(directory.problems(anyList())).thenReturn(List.of(new AssignmentDirectory.Problem(11, "P011", "Visible")));
        clearInvocations(directory);
        assertThat(assignments.forStudent(2)).isEmpty();
        verify(directory, never()).problems(anyList());
        var rows = assignments.forStudent(1);
        assertThat(rows).extracting(AssignmentStudentVO::id).containsExactly(active.id(), ended.id());
        assertThat(rows.getFirst().problems()).isEmpty();
        assertThat(rows.getLast().problems()).containsExactly(new AssignmentProblemVO("P011", "Visible"));
        verify(directory).problems(argThat(ids -> ids.size() == 2 && ids.containsAll(List.of(11L, 12L))));
        assertThat(assignments.restricted(1, 11)).isFalse();
        assertThat(assignments.restricted(1, 12)).isTrue();
        assignments.delete(7, active.id());
        assertThat(assignments.restricted(1, 12)).isFalse();
    }
}
