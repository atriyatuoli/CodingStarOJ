package com.example.pojo.entity;

import lombok.Getter;
import lombok.Setter;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("oj_test_case")
@Getter
@Setter
public class TestCaseEntity {
    @com.baomidou.mybatisplus.annotation.TableField(exist = false)
    @com.fasterxml.jackson.annotation.JsonIgnore
    private boolean fileReferences;
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long problemId;
    private Integer caseIndex;
    private String inputData;
    private String expectedOutput;
    private Boolean sample;
    private LocalDateTime createdAt;

}
