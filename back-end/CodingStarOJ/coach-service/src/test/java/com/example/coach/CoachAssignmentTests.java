package com.example.coach;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

class CoachAssignmentTests {
    static JdbcTemplate database() {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        new ResourceDatabasePopulator(new ClassPathResource("coach-schema.sql")).execute(source);
        return new JdbcTemplate(source);
    }

    static CoachRemote directory() {
        var directory = org.mockito.Mockito.mock(CoachRemote.class);
        org.mockito.Mockito.when(directory.students(org.mockito.ArgumentMatchers.anyList())).thenReturn(
                List.of(new CoachRemote.Student(1,"alice")));
        org.mockito.Mockito.when(directory.problems(org.mockito.ArgumentMatchers.anyList())).thenReturn(List.of(11L));
        return directory;
    }

    @Test
    void invalidUsernameLeavesThePreviousTargetsIntact() {
        var assignments = new CoachAssignments(database(),directory());
        var start = Instant.now();
        var edit = new CoachAssignments.Edit("Quiz",List.of("ALICE"),List.of(11L),start,start.plusSeconds(60));
        var saved = assignments.create(2,edit);
        assertThat(saved.usernames()).containsExactly("alice");
        var invalid = new CoachAssignments.Edit("Quiz",List.of("alice","unknown"),List.of(11L),start,start.plusSeconds(60));
        assertThatThrownBy(() -> assignments.update(2,saved.id(),invalid)).hasMessageContaining("unknown");
        assertThat(assignments.list(2)).containsExactly(saved);
    }

    @Test
    void restrictionMatchesBothStudentAndProblemAcrossOverlappingWindows() {
        var assignments = new CoachAssignments(database(),directory());
        var start = Instant.parse("2026-11-01T00:00:00Z");
        var end = start.plusSeconds(60);
        var request = new CoachAssignments.Edit("Quiz", List.of("alice"), List.of(11L), start, end);
        var first = assignments.create(1, request);
        assignments.create(2, request);
        assertThat(assignments.restricted(1L, 11, start)).isTrue();
        assertThat(assignments.restricted(2L, 11, start)).isFalse();
        assertThat(assignments.restricted(1L, 12, start)).isFalse();
        assignments.delete(1, first.id());
        assertThat(assignments.restricted(1L, 11, start.plusSeconds(59))).isTrue();
        assertThat(assignments.restricted(1L, 11, end)).isFalse();
    }
}
