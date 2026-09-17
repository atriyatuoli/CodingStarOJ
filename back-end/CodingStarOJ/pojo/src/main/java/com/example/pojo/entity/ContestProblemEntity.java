package com.example.pojo.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@TableName("oj_contest_problem")
@Getter
@Setter
public class ContestProblemEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long contestId;
    private Long problemId;
    private Integer orderIndex;
    private Integer score;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}