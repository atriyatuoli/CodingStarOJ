package com.example.coach;

import com.example.common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Statement;
import java.time.Instant;
import java.util.List;

@Service
@RequiredArgsConstructor
public class CoachAssignments {
    private final JdbcTemplate jdbc;
    private final CoachRemote directory;
    public record Edit(String title, List<String> usernames, List<Long> problemIds, Instant startsAt, Instant endsAt) {}
    public record View(long id, String title, List<String> usernames, List<Long> problemIds, Instant startsAt, Instant endsAt) {}

    public boolean restricted(long userId, long problem, Instant now) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM oj_coach_assignment a
                JOIN oj_coach_assignment_student s ON s.assignment_id=a.id
                JOIN oj_coach_assignment_problem p ON p.assignment_id=a.id
                WHERE s.user_id=? AND p.problem_id=? AND a.starts_at<=? AND a.ends_at>?
                """, Long.class, userId, problem, now.toEpochMilli(), now.toEpochMilli()) > 0;
    }

    @Transactional(readOnly = true)
    public List<View> list(long teacher) {
        return jdbc.queryForList("SELECT id FROM oj_coach_assignment WHERE owner_id=? ORDER BY id DESC", Long.class, teacher)
                .stream().map(this::view).toList();
    }

    @Transactional
    public View create(long teacher, Edit edit) {
        var students = resolveTargets(edit);
        var key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement(
                    "INSERT INTO oj_coach_assignment(owner_id,title,starts_at,ends_at) VALUES (?,?,?,?)",
                    Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, teacher);
            statement.setString(2, edit.title().strip());
            statement.setLong(3, edit.startsAt().toEpochMilli());
            statement.setLong(4, edit.endsAt().toEpochMilli());
            return statement;
        }, key);
        long id = key.getKey().longValue();
        targets(id, edit, students);
        return audit(teacher,view(id),"CREATE");
    }

    @Transactional
    public View update(long teacher, long id, Edit edit) {
        var students = resolveTargets(edit);
        requireOwner(teacher, id);
        jdbc.update("UPDATE oj_coach_assignment SET title=?,starts_at=?,ends_at=? WHERE id=?",
                edit.title().strip(), edit.startsAt().toEpochMilli(), edit.endsAt().toEpochMilli(), id);
        jdbc.update("DELETE FROM oj_coach_assignment_student WHERE assignment_id=?", id);
        jdbc.update("DELETE FROM oj_coach_assignment_problem WHERE assignment_id=?", id);
        targets(id, edit, students);
        return audit(teacher,view(id),"UPDATE");
    }

    @Transactional
    public void delete(long teacher, long id) {
        requireOwner(teacher, id);
        audit(teacher,view(id),"DELETE");
        jdbc.update("DELETE FROM oj_coach_assignment WHERE id=?", id);
    }

    private void requireOwner(long teacher, long id) {
        if (jdbc.queryForList("SELECT id FROM oj_coach_assignment WHERE id=? AND owner_id=? FOR UPDATE",
                Long.class, id, teacher).isEmpty()) throw new BusinessException(404, "作业不存在");
    }

    private List<CoachRemote.Student> resolveTargets(Edit edit) {
        validate(edit);
        var names = edit.usernames().stream().map(String::strip).distinct().toList();
        var students = directory.students(names);
        var unknown = names.stream().filter(name -> students.stream().noneMatch(student -> name.equalsIgnoreCase(student.username()))).toList();
        if (!unknown.isEmpty()) throw new BusinessException(400,"无法匹配学生账号：" + String.join("、",unknown));
        var ids = edit.problemIds().stream().distinct().toList();
        var available = directory.problems(ids);
        var missing = ids.stream().filter(id -> !available.contains(id)).toList();
        if (!missing.isEmpty()) throw new BusinessException(400,"题目不存在或已归档：" + missing);
        return students.stream().filter(s -> names.stream().anyMatch(n -> n.equalsIgnoreCase(s.username()))).distinct().toList();
    }

    private View audit(long teacher, View view, String operation) {
        jdbc.update("""
                INSERT INTO oj_coach_assignment_audit(assignment_id,teacher_id,operation,recorded_at,starts_at,ends_at,students,problems)
                VALUES (?,?,?,?,?,?,?,?)
                """,view.id(),teacher,operation,System.currentTimeMillis(),view.startsAt().toEpochMilli(),
                view.endsAt().toEpochMilli(),String.join(",",view.usernames()),view.problemIds().toString());
        return view;
    }

    private void targets(long id, Edit edit,List<CoachRemote.Student> students) {
        students.forEach(student -> jdbc.update("INSERT INTO oj_coach_assignment_student VALUES (?,?,?)", id,student.id(),student.username()));
        edit.problemIds().stream().distinct().forEach(problem ->
                jdbc.update("INSERT INTO oj_coach_assignment_problem VALUES (?,?)", id, problem));
    }

    private View view(long id) {
        var names = jdbc.queryForList("SELECT username FROM oj_coach_assignment_student WHERE assignment_id=? ORDER BY username", String.class, id);
        var problems = jdbc.queryForList("SELECT problem_id FROM oj_coach_assignment_problem WHERE assignment_id=? ORDER BY problem_id", Long.class, id);
        return jdbc.queryForObject("SELECT * FROM oj_coach_assignment WHERE id=?", (r,n) ->
                new View(id, r.getString("title"), names, problems, Instant.ofEpochMilli(r.getLong("starts_at")),
                        Instant.ofEpochMilli(r.getLong("ends_at"))), id);
    }

    private void validate(Edit edit) {
        if (edit == null || edit.title() == null || edit.title().isBlank() || edit.title().length() > 160
                || edit.startsAt() == null || edit.endsAt() == null || !edit.endsAt().isAfter(edit.startsAt())
                || edit.usernames() == null || edit.usernames().isEmpty() || edit.usernames().size() > 500
                || edit.usernames().stream().anyMatch(name -> name == null || name.isBlank() || name.length() > 128)
                || edit.problemIds() == null || edit.problemIds().isEmpty() || edit.problemIds().size() > 500
                || edit.problemIds().stream().anyMatch(id -> id == null || id <= 0)) {
            throw new BusinessException(400, "请填写有效的作业名称、学生、题目及起止时间");
        }
    }
}
