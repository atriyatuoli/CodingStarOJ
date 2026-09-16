package com.example.pojo.entity;

import lombok.Getter;
import lombok.Setter;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("oj_knowledge_tag")
@Getter
@Setter
public class KnowledgeTagEntity {
    @TableId(type = IdType.INPUT)
    private String code;
    private String category;
    private String displayName;
    private Boolean active;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

}
