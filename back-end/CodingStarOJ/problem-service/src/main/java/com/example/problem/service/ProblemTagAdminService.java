package com.example.problem.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.exception.BusinessException;
import com.example.pojo.dto.ProblemTagDTO;
import com.example.pojo.entity.KnowledgeTagEntity;
import com.example.pojo.vo.ManagedTagPageVO;
import com.example.pojo.enums.ProblemTagCategory;
import com.example.problem.mapper.KnowledgeTagMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class ProblemTagAdminService {

    private final KnowledgeTagMapper mapper;

    @Transactional(readOnly = true)
    public ManagedTagPageVO list(int page, int size, String keyword, String category, Boolean active) {
        if (page < 1 || size < 1 || size > 100 || keyword.length() > 64 || category.length() > 32) {
            throw new BusinessException(400, "分页或筛选参数无效");
        }
        String term = keyword.strip();
        var counts = new LinkedHashMap<String, Long>();
        for (String name : customCategories()) counts.put(name, 0L);
        long total = 0;
        for (var group : mapper.categoryCounts(term, active)) {
            counts.put(group.category(), group.amount());
            if (category.isEmpty() || category.equals(group.category())) total += group.amount();
        }
        int current = (int) Math.min(page, Math.max(1L, (total + size - 1) / size));
        return new ManagedTagPageVO(total == 0 ? List.of() :
                mapper.listManaged(term, active, category, size, (current - 1L) * size), current, size, total, counts);
    }

    public List<String> customCategories() {
        return mapper.customCategories();
    }

    private boolean builtIn(String value) {
        return Arrays.stream(ProblemTagCategory.values()).anyMatch(category -> category.name().equals(value));
    }

    @Transactional
    public void createCategory(String displayName) {
        String name = displayName == null ? "" : displayName.strip();
        if (name.isEmpty() || name.length() > 32 || name.startsWith("@") || name.chars().anyMatch(Character::isISOControl)) {
            throw new BusinessException(400, "大类名称需为 1 到 32 个可显示字符，不能以 @ 开头");
        }
        if (builtIn(name.toUpperCase(Locale.ROOT)) || List.of("全部", "算法", "数据结构", "技巧", "语法").contains(name)
                || customCategories().stream().anyMatch(name::equalsIgnoreCase)) {
            throw new BusinessException(409, "大类名称已存在");
        }
        // Root entries share the catalog. Their reserved codes cannot be used as problem tag codes.
        KnowledgeTagEntity root = new KnowledgeTagEntity();
        root.setCode("@CATEGORY:" + name);
        root.setCategory("@ROOT");
        root.setDisplayName(name);
        root.setActive(false);
        root.setCreatedAt(LocalDateTime.now());
        root.setUpdatedAt(root.getCreatedAt());
        try {
            mapper.insert(root);
        } catch (DuplicateKeyException conflict) {
            throw new BusinessException(409, "大类名称已存在");
        }
    }

    @Transactional
    public String create(ProblemTagDTO input) {
        boolean automatic = input.code() == null || input.code().isBlank();
        KnowledgeTagEntity tag = validate(input, automatic ? generateCode() : input.code());
        tag.setActive(true);
        tag.setCreatedAt(tag.getUpdatedAt());
        for (int attempt = 0; attempt < 3; attempt++) {
            if (attempt > 0) tag.setCode(generateCode());
            try {
                mapper.insert(tag);
                return tag.getCode();
            } catch (DuplicateKeyException conflict) {
                if (!automatic) throw new BusinessException(409, "知识点编号已存在，请换一个编号或留空自动生成");
            }
        }
        throw new BusinessException(409, "未能生成可用的知识点编号，请重试");
    }

    private String generateCode() {
        return "TAG_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10).toUpperCase(Locale.ROOT);
    }

    @Transactional
    public void edit(String code, ProblemTagDTO input) {
        KnowledgeTagEntity tag = validate(input, input.code());
        if (!tag.getCode().equals(code)) throw new BusinessException(400, "知识点编号不可修改");
        lock(code);
        mapper.updateById(tag);
    }

    @Transactional
    public void setActive(String code, boolean active) {
        lock(code);
        if (!active && (mapper.countProblems(code) > 0 || mapper.findReferencingTask(code) != null)) {
            throw new BusinessException(409, "已有题目或 AI 出题任务引用此知识点，无法停用");
        }
        mapper.update(null, Wrappers.<KnowledgeTagEntity>lambdaUpdate()
                .eq(KnowledgeTagEntity::getCode, code)
                .set(KnowledgeTagEntity::getActive, active)
                .set(KnowledgeTagEntity::getUpdatedAt, LocalDateTime.now()));
    }

    private void lock(String code) {
        if (!code.equals(mapper.lockCode(code))) throw new BusinessException(404, "知识点不存在");
    }

    private KnowledgeTagEntity validate(ProblemTagDTO input, String requestedCode) {
        String code = requestedCode == null ? "" : requestedCode.strip().toUpperCase(Locale.ROOT);
        String name = input.displayName() == null ? "" : input.displayName().strip();
        if (!code.matches("[A-Z0-9_-]{2,64}")) throw new BusinessException(400, "编号需为 2 到 64 位字母、数字、下划线或短横线");
        if (name.isEmpty() || name.length() > 64 || name.chars().anyMatch(Character::isISOControl)) {
            throw new BusinessException(400, "知识点名称需为 1 到 64 个可显示字符");
        }
        if (input.category() == null || (!builtIn(input.category()) && !customCategories().contains(input.category()))) {
            throw new BusinessException(400, "请选择有效的知识点分类");
        }
        KnowledgeTagEntity tag = new KnowledgeTagEntity();
        tag.setCode(code);
        tag.setDisplayName(name);
        tag.setCategory(input.category());
        tag.setUpdatedAt(LocalDateTime.now());
        return tag;
    }
}
