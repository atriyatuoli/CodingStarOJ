package com.example.problem.ai;

import com.example.clients.judge.SandboxSlots;
import com.example.common.aigen.InputSpec;
import com.example.common.aigen.InputSpecValidator;
import com.example.common.exception.BusinessException;
import com.example.common.judge.CaseFiles;
import com.example.common.judge.TestCaseInputNormalizer;
import com.example.judge.api.SandboxExecutionService;
import com.example.pojo.enums.Language;
import com.example.problem.ai.AiProblemGenerationAgentClient.GeneratorPlan;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/** Only the execution service is allowed to compile/run the untrusted input generator. */
public final class ProblemGenerator {
    private ProblemGenerator() {}

    public enum Failure { COMPILE, TIMEOUT, MEMORY, OUTPUT, RUNTIME, INVALID, DUPLICATE, UNSTABLE, UNAVAILABLE }
    public static final class Rejected extends BusinessException {
        public Rejected(Failure failure) {
            super(failure == Failure.UNAVAILABLE ? 503 : 422, "GENERATOR_" + failure.name());
        }
    }

    public static List<String> generate(SandboxExecutionService sandbox, SandboxSlots slots,
            SandboxExecutionService.ExecutionAttempt attempt, GeneratorPlan plan, InputSpec spec,
            Long seed, List<String> samples, Runnable checkLease) {
        return generateChecked(sandbox, slots, attempt, plan, spec, seed, samples, checkLease, () -> {}).inputs();
    }

    public record Result(List<String> inputs, boolean rescaled) {}

    public static Result generateChecked(SandboxExecutionService sandbox, SandboxSlots slots,
            SandboxExecutionService.ExecutionAttempt attempt, GeneratorPlan plan, InputSpec spec,
            Long seed, List<String> samples, Runnable checkLease, Runnable accepted) {
        if (!"CPP17".equals(plan.language()) || plan.cases().isEmpty() || plan.cases().size() > 30)
            throw new Rejected(Failure.INVALID);
        int[] bounds = arrayBounds(spec);
        if (bounds != null && (plan.cases().stream().noneMatch(item -> item.size() == bounds[0])
                || plan.cases().stream().noneMatch(item -> item.size() == bounds[1]))) throw new Rejected(Failure.INVALID);
        checkLease.run();
        var compilation = execute(slots, () -> sandbox.compile(attempt, Language.CPP17, plan.sourceCode()));
        if (!compilation.success() || compilation.program() == null) throw new Rejected(Failure.COMPILE);
        var seen = new java.util.HashMap<String, Integer>();
        for (int i = 0; i < samples.size(); i++) seen.put(canonicalHash(samples.get(i)), -(i + 1));
        var reserved = new HashSet<Integer>();
        plan.cases().forEach(item -> reserved.add(item.size()));
        var acceptedSizes = new HashSet<Integer>();
        boolean rescaled = false;
        var result = new ArrayList<String>();
        long total = 0;
        for (var item : plan.cases()) {
            int index = result.size() + 1;
            int size = item.size();
            if (bounds != null && (size < bounds[0] || size > bounds[1])) throw new Rejected(Failure.INVALID);
            for (int retry = 0; ; retry++) {
                String args = (seed == null ? 0L : seed) + " " + index + " " + plan.cases().size() + " " + size + "\n";
                checkLease.run();
                String input = run(sandbox, slots, attempt, compilation.program(), args);
                int bytes = TestCaseInputNormalizer.utf8Length(input);
                if (bytes > CaseFiles.INPUT || total + bytes > CaseFiles.TOTAL) throw new Rejected(Failure.OUTPUT);
                if (input.isBlank() || !InputSpecValidator.validate(input, spec).isEmpty()) throw new Rejected(Failure.INVALID);
                if (bounds != null && !input.lines().findFirst().orElse("").trim().equals(Integer.toString(size)))
                    throw new Rejected(Failure.INVALID);
                Integer previous = seen.putIfAbsent(canonicalHash(input), index);
                if (previous != null) {
                    // Only rescale a bound array. Never lose the sole minimum or maximum.
                    int next = -1;
                    if (retry == 0 && bounds != null && (acceptedSizes.contains(size)
                            || (size != bounds[0] && size != bounds[1]))) {
                        next = nearestUnused(size, bounds, reserved);
                    }
                    LOG.info("Generator collision task={} case={} against={} index={} rescale={}",
                            attempt.taskId(), index, previous < 0 ? "sample" : "case", Math.abs(previous), next >= 0);
                    if (next < 0) throw new Rejected(Failure.DUPLICATE);
                    reserved.add(next);
                    rescaled = true;
                    size = next;
                    continue;
                }
                checkLease.run();
                if (!input.equals(run(sandbox, slots, attempt, compilation.program(), args)))
                    throw new Rejected(Failure.UNSTABLE);
                acceptedSizes.add(size);
                result.add(CaseFiles.store(input, CaseFiles.INPUT));
                accepted.run();
                total += bytes;
                break;
            }
        }
        return new Result(List.copyOf(result), rescaled);
    }

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(ProblemGenerator.class);

    private static int nearestUnused(int size, int[] bounds, java.util.Set<Integer> reserved) {
        for (int delta = 1; delta <= reserved.size() + 1; delta++) {
            if (size + delta <= bounds[1] && !reserved.contains(size + delta)) return size + delta;
            if (size - delta >= bounds[0] && !reserved.contains(size - delta)) return size - delta;
        }
        return -1;
    }

    private static String run(SandboxExecutionService sandbox, SandboxSlots slots,
            SandboxExecutionService.ExecutionAttempt attempt, SandboxExecutionService.CompiledProgram program,
            String args) {
        var run = execute(slots, () -> sandbox.run(attempt, program, args, 3000, 256));
        if (run.timedOut()) throw new Rejected(Failure.TIMEOUT);
        if (run.memoryExceeded()) throw new Rejected(Failure.MEMORY);
        if (run.outputExceeded()) throw new Rejected(Failure.OUTPUT);
        if (!run.trustedMetrics() || run.exitCode() != 0 || run.stdout() == null)
            throw new Rejected(Failure.RUNTIME);
        return TestCaseInputNormalizer.normalizeLineEndings(run.stdout());
    }

    private static String canonicalHash(String value) {
        return CaseFiles.hash(TestCaseInputNormalizer.canonicalizeForDuplicateCheck(value));
    }

    private static <T> T execute(SandboxSlots slots, java.util.concurrent.Callable<T> call) {
        try { return slots.call(call); }
        catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new Rejected(Failure.UNAVAILABLE);
        } catch (Exception unavailable) { throw new Rejected(Failure.UNAVAILABLE); }
    }

    private static int[] arrayBounds(InputSpec spec) {
        if (spec.lines().size() != 2 || spec.lines().stream().anyMatch(l -> !l.repeat().equals("1")
                || l.tokens().size() != 1)) return null;
        var head = spec.lines().getFirst().tokens().getFirst();
        var element = spec.lines().getLast().tokens().getFirst();
        if (head.name() == null || !head.name().equals(element.countRef())
                || !(element.type().equals("INT") || element.type().equals("LONG"))) return null;
        long low = Math.max(0L, head.min() == null ? 1 : head.min());
        long high = Math.min(1_000_000L, head.max() == null ? 1_000_000L : head.max());
        if (spec.maxTotalTokens() != null) high = Math.min(high, spec.maxTotalTokens() - 1L);
        int bytes = Math.min(CaseFiles.INPUT, spec.maxBytes() == null ? CaseFiles.INPUT : spec.maxBytes());
        high = Math.min(high, (bytes - 32) / (element.type().equals("INT") ? 12 : 21));
        if (low > high) throw new Rejected(Failure.INVALID);
        return new int[]{(int) low, (int) high};
    }
}
