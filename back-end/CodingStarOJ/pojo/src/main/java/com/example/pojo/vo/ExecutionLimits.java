package com.example.pojo.vo;

import com.example.pojo.enums.Language;

import java.util.LinkedHashMap;
import java.util.Map;

/** Effective per-execution limits sent to the sandbox. */
public record ExecutionLimits(long timeLimitMs, long memoryLimitMb) {
    public static ExecutionLimits forLanguage(Language language, long baseTimeMs, long baseMemoryMb) {
        int multiplier = language == Language.PYTHON3 ? 2 : 1;
        return new ExecutionLimits(Math.multiplyExact(baseTimeMs, multiplier), Math.multiplyExact(baseMemoryMb, multiplier));
    }

    public static Map<Language, ExecutionLimits> forLanguages(Iterable<Language> languages, long timeMs, long memoryMb) {
        var limits = new LinkedHashMap<Language, ExecutionLimits>();
        for (Language language : languages) limits.put(language, forLanguage(language, timeMs, memoryMb));
        return limits;
    }
}
