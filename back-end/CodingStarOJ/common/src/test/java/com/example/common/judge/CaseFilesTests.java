package com.example.common.judge;

import com.example.common.exception.BusinessException;
import com.example.pojo.entity.TestCaseEntity;
import java.nio.file.*;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class CaseFilesTests {
    @Test void verifiesContentAndBudgets(@TempDir Path dir) throws Exception {
        String old = System.setProperty("codingstar.case.dir", dir.toString());
        try {
            String data = "汉".repeat(30000);
            String ref = CaseFiles.store(data, CaseFiles.INPUT);
            assertTrue(CaseFiles.referenced(ref));
            assertEquals(ref, CaseFiles.store(data, CaseFiles.INPUT));
            assertEquals(data, CaseFiles.read(ref));
            assertEquals(90000, CaseFiles.bytes(ref));
            assertEquals(ref, CaseFiles.read(CaseFiles.store(ref, CaseFiles.INPUT)));
            assertThrows(BusinessException.class, () -> CaseFiles.store(data, 89999));
            var row = new TestCaseEntity();
            row.setInputData(ref);
            assertThrows(BusinessException.class, () -> CaseFiles.checkTotal(Collections.nCopies(3000,row)));
            String hash = CaseFiles.hash(data);
            Path path = dir.resolve(hash.substring(0,2)).resolve(hash);
            Files.writeString(path, "x".repeat(90000));
            assertThrows(BusinessException.class, () -> CaseFiles.read(ref));
            Files.delete(path);
            assertThrows(BusinessException.class, () -> CaseFiles.input(row));
        } finally {
            if (old == null) System.clearProperty("codingstar.case.dir");
            else System.setProperty("codingstar.case.dir",old);
        }
    }
}
