package com.example.common.judge;

import com.example.common.exception.BusinessException;
import com.example.pojo.entity.TestCaseEntity;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;

/** Immutable private files shared by the problem writer and read-only submission workers. */
public final class CaseFiles {
    public static final int INPUT = 16 << 20;
    public static final int OUTPUT = 8 << 20;
    public static final int TOTAL = 256 << 20;
    public static final int SAMPLE = 1 << 20;
    public static final int SOURCE = 128 << 10;
    private static final int INLINE = 64 << 10;
    private static final String PREFIX = "\0CSOJ1:";
    private static final Pattern REF = Pattern.compile(Pattern.quote(PREFIX) + "([0-9]{1,8}):([a-f0-9]{64})");
    private CaseFiles() {}

    private static Path root() {
        String dir = System.getenv("CODINGSTAR_CASE_DIR");
        return Path.of(System.getProperty("codingstar.case.dir", dir == null || dir.isBlank()
                ? Path.of(System.getProperty("user.home"), ".codingstaroj", "case-files").toString() : dir));
    }

    public static boolean referenced(String value) {
        return value != null && value.startsWith(PREFIX) && REF.matcher(value).matches();
    }

    public static String hash(String text) { return hash(text.getBytes(StandardCharsets.UTF_8)); }

    private static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private static BusinessException unavailable() {
        return new BusinessException(503, "EVALUATION_DATA_UNAVAILABLE");
    }

    /** Only call at the boundary taking literal input. Even a reference-shaped literal is stored as text. */
    public static String store(String literal, int limit) {
        byte[] bytes = literal.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > limit) throw new BusinessException(422, "CASE_BYTE_LIMIT");
        if (bytes.length <= INLINE && !literal.startsWith(PREFIX)) return literal;
        String digest = hash(bytes);
        Path directory = root().resolve(digest.substring(0, 2));
        Path file = directory.resolve(digest);
        String reference = PREFIX + bytes.length + ":" + digest;
        try {
            Files.createDirectories(directory);
            if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
                Path tmp = Files.createTempFile(directory, ".case-", ".tmp");
                try {
                    Files.write(tmp, bytes);
                    try { Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE); }
                    catch (FileAlreadyExistsException race) { /* verify competing writer below */ }
                } finally { Files.deleteIfExists(tmp); }
            }
            verified(reference);
            return reference;
        } catch (IOException e) { throw unavailable(); }
    }

    private static byte[] verified(String reference) {
        var match = REF.matcher(reference);
        if (!match.matches()) throw unavailable();
        int length = Integer.parseInt(match.group(1));
        if (length > INPUT) throw unavailable();
        String digest = match.group(2);
        Path file = root().resolve(digest.substring(0, 2)).resolve(digest);
        try (var stream = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = stream.readNBytes(length + 1);
            if (bytes.length != length || !digest.equals(hash(bytes))) throw unavailable();
            return bytes;
        } catch (IOException e) { throw unavailable(); }
    }

    public static String read(String value) {
        return referenced(value) ? new String(verified(value), StandardCharsets.UTF_8) : value;
    }

    public static String input(TestCaseEntity row) {
        return Boolean.TRUE.equals(row.getSample()) ? row.getInputData() : read(row.getInputData());
    }

    public static String output(TestCaseEntity row) {
        return Boolean.TRUE.equals(row.getSample()) ? row.getExpectedOutput() : read(row.getExpectedOutput());
    }

    public static int bytes(String value) {
        if (!referenced(value)) return TestCaseInputNormalizer.utf8Length(value);
        return Integer.parseInt(value.substring(PREFIX.length(), value.lastIndexOf(':')));
    }

    public static void checkTotal(List<TestCaseEntity> cases) {
        long total = 0;
        for (var row : cases) {
            if (Boolean.TRUE.equals(row.getSample())) continue;
            total += (long) bytes(row.getInputData()) + bytes(row.getExpectedOutput());
            if (total > TOTAL) throw new BusinessException(422, "PROBLEM_CASE_BYTE_LIMIT");
        }
    }
}
