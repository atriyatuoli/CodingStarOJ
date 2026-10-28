package com.example.contest.controller;

import com.example.submission.controller.SubmissionController;

import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.GetMapping;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code GET /api/submissions/mine} 不能落进 {@code GET /api/submissions/{id}}。
 *
 * <p>Spring 的路径匹配优先精确字面量，所以 {@code /mine} 不会被当作 id 走 Long 转换；
 * 但这个结论依赖两件事，任何一件被改动都会把 400/500 变成用户看到的结果：
 * 字面量映射仍然存在，且它不带任何路径变量。这里把两件事都钉住。</p>
 */
class SubmissionControllerMappingTests {
    private static final String LIST_MINE_PATH = "/mine";

    @Test
    void mineIsMappedAsALiteralPathWithNoPathVariables() {
        Method method = listMineMethod();

        GetMapping mapping = method.getAnnotation(GetMapping.class);
        assertThat(mapping).isNotNull();
        assertThat(List.of(mapping.value())).containsExactly(LIST_MINE_PATH);
        assertThat(mapping.path()).isEmpty();
        assertThat(method.getParameters())
                .as("字面量路径必须不声明任何 @PathVariable")
                .noneMatch(parameter -> parameter.isAnnotationPresent(
                        org.springframework.web.bind.annotation.PathVariable.class));
    }

    @Test
    void detailIsStillTheNumericPathVariableRoute() {
        Method method = Arrays.stream(SubmissionController.class.getDeclaredMethods())
                .filter(candidate -> candidate.isAnnotationPresent(GetMapping.class))
                .filter(candidate -> List.of(candidate.getAnnotation(GetMapping.class).value()).contains("/{id}"))
                .findFirst()
                .orElseThrow();

        assertThat(method.getReturnType().getSimpleName()).isEqualTo("Result");
        assertThat(method.getParameterTypes()).containsExactly(Long.class);
    }

    /** 两个映射的路径不同，因此不存在同路径冲突；字面量与变量也不会互相覆盖。 */
    @Test
    void mineAndDetailAreDistinctLiteralPaths() {
        List<String> mapped = Arrays.stream(SubmissionController.class.getDeclaredMethods())
                .filter(candidate -> candidate.isAnnotationPresent(GetMapping.class))
                .flatMap(candidate -> Arrays.stream(candidate.getAnnotation(GetMapping.class).value()))
                .toList();

        assertThat(mapped).contains(LIST_MINE_PATH, "/{id}");
        assertThat(mapped).doesNotContain("/{id}/mine");
    }

    private Method listMineMethod() {
        return Arrays.stream(SubmissionController.class.getDeclaredMethods())
                .filter(candidate -> candidate.isAnnotationPresent(GetMapping.class))
                .filter(candidate -> List.of(candidate.getAnnotation(GetMapping.class).value()).contains(LIST_MINE_PATH))
                .findFirst()
                .orElseThrow(() -> new AssertionError("GET /api/submissions/mine is not mapped"));
    }
}
