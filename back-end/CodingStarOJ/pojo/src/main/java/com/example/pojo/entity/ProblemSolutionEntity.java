package com.example.pojo.entity;

import lombok.Getter;
import lombok.Setter;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("oj_problem_solution")
@Getter
@Setter
public class ProblemSolutionEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long problemId;
    private String language;
    private String sourceCode;
    private Integer version;
    private Boolean active;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

}
