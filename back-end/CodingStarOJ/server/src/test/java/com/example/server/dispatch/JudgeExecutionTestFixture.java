package com.example.submission.dispatch;

import com.example.pojo.entity.SubmissionCaseEntity;
import com.example.submission.mapper.SubmissionCaseMapper;
import java.util.function.BooleanSupplier;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Keep existing scoring/metrics unit tests focused; HTTP recovery tests use the actual store. */
public final class JudgeExecutionTestFixture {
    private JudgeExecutionTestFixture() { }
    public static JudgeExecutionStore allow(SubmissionCaseMapper cases) {
        var store = mock(JudgeExecutionStore.class);
        when(store.isOwned(any())).thenReturn(true);
        when(cases.insert(any(SubmissionCaseEntity.class))).thenReturn(1);
        doAnswer(call -> ((BooleanSupplier)call.getArgument(1)).getAsBoolean()).when(store).progress(any(),any());
        doAnswer(call -> ((BooleanSupplier)call.getArgument(1)).getAsBoolean()).when(store).finish(any(),any());
        return store;
    }
}
