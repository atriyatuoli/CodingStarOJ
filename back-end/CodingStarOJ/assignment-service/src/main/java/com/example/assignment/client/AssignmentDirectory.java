package com.example.assignment.client;

import java.util.List;

/** Only identity and visible catalogue facts are needed to assign an exercise. */
public interface AssignmentDirectory {
    record Student(long id, String username) {}
    record Problem(long id, String problemKey, String title) {}

    List<Student> students(List<String> usernames);
    List<Problem> problems(List<Long> ids);
}
