package com.example.assignment.service.impl;

import com.example.assignment.client.AssignmentDirectory;
import com.example.assignment.mapper.AssignmentMapper;
import com.example.assignment.service.AssignmentService;
import com.example.common.exception.BusinessException;
import com.example.pojo.dto.AssignmentEditDTO;
import com.example.pojo.entity.AssignmentEntity;
import com.example.pojo.entity.AssignmentStudentEntity;
import com.example.pojo.vo.AssignmentProblemVO;
import com.example.pojo.vo.AssignmentStudentVO;
import com.example.pojo.vo.AssignmentVO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class AssignmentServiceImpl implements AssignmentService {
    private static final int MAX_TARGETS = 500;
    private final AssignmentMapper mapper;
    private final AssignmentDirectory directory;
    private final TransactionTemplate transactions;
    private final Clock clock;

    @Override
    public boolean restricted(long studentId, long problemId) {
        return mapper.restricted(studentId, problemId, clock.millis());
    }

    @Override
    public List<AssignmentStudentVO> forStudent(long studentId) {
        var rows = mapper.findStarted(studentId, clock.millis());
        var ids = rows.stream().flatMap(row -> row.getProblemIds().stream()).distinct().toList();
        var visible = new HashMap<Long, AssignmentProblemVO>();
        // The catalogue rechecks publication and contest visibility, also for ended assignments.
        for (int start = 0; start < ids.size(); start += MAX_TARGETS) {
            var batch = ids.subList(start, Math.min(start + MAX_TARGETS, ids.size()));
            for (var problem : directory.problems(batch)) {
                if (!batch.contains(problem.id()) || problem.problemKey() == null || problem.title() == null)
                    throw new BusinessException(503, "题目核验失败");
                visible.put(problem.id(), new AssignmentProblemVO(problem.problemKey(), problem.title()));
            }
        }
        return rows.stream().map(row -> new AssignmentStudentVO(row.getId(), row.getTitle(),
                Instant.ofEpochMilli(row.getStartsAt()), Instant.ofEpochMilli(row.getEndsAt()),
                row.getProblemIds().stream().map(visible::get).filter(Objects::nonNull).toList())).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<AssignmentVO> list(long teacherId) {
        var rows = mapper.findOwned(teacherId, null);
        if (rows.isEmpty()) return List.of();
        var roster = mapper.findRoster(teacherId, null).stream().collect(Collectors.groupingBy(
                AssignmentStudentEntity::assignmentId,
                Collectors.mapping(AssignmentStudentEntity::username, Collectors.toList())));
        return rows.stream().map(row -> view(row, roster.getOrDefault(row.getId(), List.of()))).toList();
    }

    @Override
    public AssignmentVO create(long teacherId, AssignmentEditDTO edit) {
        return save(teacherId, null, edit);
    }

    @Override
    public AssignmentVO update(long teacherId, long id, AssignmentEditDTO edit) {
        return save(teacherId, id, edit);
    }

    private AssignmentVO save(long owner, Long id, AssignmentEditDTO edit) {
        validate(edit);
        var row = new AssignmentEntity();
        row.setId(id);
        row.setOwnerId(owner);
        row.setTitle(edit.title().strip());
        row.setStartsAt(edit.startsAt().toEpochMilli());
        row.setEndsAt(edit.endsAt().toEpochMilli());
        row.setProblemIds(edit.problemIds().stream().distinct().sorted().toList());

        // Resolve external facts before acquiring a database connection or row lock.
        var students = students(edit.usernames());
        var available = directory.problems(row.getProblemIds()).stream().map(AssignmentDirectory.Problem::id)
                .collect(Collectors.toSet());
        if (!available.containsAll(row.getProblemIds()))
            throw new BusinessException(400, "请选择已发布、未归档且当前对学生可见的练习题");

        return transactions.execute(status -> {
            if (id == null) {
                mapper.insert(row);
            } else {
                requireOwner(owner, id);
                mapper.updateDetails(row);
                mapper.clearRoster(id);
                mapper.clearProblems(id);
            }
            mapper.insertRoster(students.stream().map(s ->
                    new AssignmentStudentEntity(row.getId(), s.id(), s.username())).toList());
            mapper.insertProblems(row.getId(), row.getProblemIds());
            return audit(row, id == null ? "CREATE" : "UPDATE");
        });
    }

    @Override
    @Transactional
    public void delete(long teacherId, long id) {
        requireOwner(teacherId, id);
        audit(mapper.findOwned(teacherId, id).getFirst(), "DELETE");
        mapper.deleteById(id);
    }

    private void requireOwner(long owner, long id) {
        if (mapper.lockOwned(owner, id) == null) throw new BusinessException(404, "作业不存在");
    }

    private AssignmentVO audit(AssignmentEntity row, String operation) {
        var names = mapper.findRoster(row.getOwnerId(), row.getId()).stream()
                .map(AssignmentStudentEntity::username).toList();
        mapper.insertAudit(row, operation, clock.millis(), String.join(",", names), row.getProblemIds().toString());
        return view(row, names);
    }

    private AssignmentVO view(AssignmentEntity row, List<String> names) {
        return new AssignmentVO(row.getId(), row.getTitle(), names, row.getProblemIds(),
                Instant.ofEpochMilli(row.getStartsAt()), Instant.ofEpochMilli(row.getEndsAt()));
    }

    private List<AssignmentDirectory.Student> students(List<String> usernames) {
        var names = usernames.stream().map(String::strip).distinct().toList();
        var matches = directory.students(names);
        var missing = names.stream().filter(name -> matches.stream()
                .noneMatch(student -> name.equalsIgnoreCase(student.username()))).toList();
        if (!missing.isEmpty()) throw new BusinessException(400, "无法匹配学生账号：" + String.join("、", missing));
        return matches.stream().filter(s -> names.stream()
                .anyMatch(name -> name.equalsIgnoreCase(s.username()))).distinct().toList();
    }

    private void validate(AssignmentEditDTO edit) {
        if (edit == null || edit.title() == null || edit.title().isBlank() || edit.title().length() > 160
                || edit.startsAt() == null || edit.endsAt() == null || !edit.endsAt().isAfter(edit.startsAt())
                || edit.usernames() == null || edit.usernames().isEmpty() || edit.usernames().size() > MAX_TARGETS
                || edit.usernames().stream().anyMatch(name -> name == null || name.isBlank() || name.length() > 128)
                || edit.problemIds() == null || edit.problemIds().isEmpty() || edit.problemIds().size() > MAX_TARGETS
                || edit.problemIds().stream().anyMatch(id -> id == null || id <= 0)) {
            throw new BusinessException(400, "请填写有效的作业名称、学生、题目及起止时间");
        }
    }
}
