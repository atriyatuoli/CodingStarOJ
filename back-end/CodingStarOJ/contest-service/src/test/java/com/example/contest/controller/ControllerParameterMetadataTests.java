package com.example.contest.controller;

import com.example.problem.controller.ProblemAdminController;
import com.example.problem.controller.ProblemSolutionController;
import com.example.problem.controller.ProblemTestCaseAdminController;

import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.PathVariable;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ControllerParameterMetadataTests {
    private static final List<Class<?>> CONTROLLERS = List.of(
            ProblemAdminController.class,
            ProblemSolutionController.class,
            ProblemTestCaseAdminController.class,
            ContestController.class,
            ContestAdminController.class
    );

    @Test
    void mvcPathVariablesHaveExplicitNamesAndJavaParameterMetadata() {
        for (Class<?> controller : CONTROLLERS) {
            for (Method method : controller.getDeclaredMethods()) {
                for (Parameter parameter : method.getParameters()) {
                    PathVariable pathVariable = parameter.getAnnotation(PathVariable.class);
                    if (pathVariable == null) continue;

                    String configuredName = pathVariable.name().isBlank()
                            ? pathVariable.value()
                            : pathVariable.name();
                    assertThat(configuredName)
                            .as("explicit @PathVariable name for %s#%s", controller.getSimpleName(), method.getName())
                            .isNotBlank();
                    assertThat(parameter.isNamePresent())
                            .as("-parameters metadata for %s#%s", controller.getSimpleName(), method.getName())
                            .isTrue();
                }
            }
        }
    }
}