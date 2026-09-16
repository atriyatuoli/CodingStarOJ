package com.example.pojo.entity;

import lombok.Getter;
import lombok.Setter;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("oj_problem_tag")
@Getter
@Setter
public class ProblemTagEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long problemId;
    private String tagCode;
    private LocalDateTime createdAt;

}
