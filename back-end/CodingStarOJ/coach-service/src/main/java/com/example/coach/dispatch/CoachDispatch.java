package com.example.coach.dispatch;

import com.example.coach.mapper.CoachTaskMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@RequiredArgsConstructor
public class CoachDispatch {
    private final CoachTaskMapper tasks;

    public List<String> pending() {
        return tasks.pendingIds();
    }

    public void confirmed(String id) {
        tasks.confirmPublished(id);
    }

    public void received(String id) {
        tasks.markReceived(id);
    }
}
