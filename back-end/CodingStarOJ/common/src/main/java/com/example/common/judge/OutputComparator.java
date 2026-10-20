package com.example.common.judge;

import cn.hutool.core.util.StrUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * 输出比较器
 * 使用Hutool工具类简化字符串处理
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
public class OutputComparator {

    /**
     * 判断实际输出和期望输出是否匹配
     * 比较时会进行标准化处理：统一换行符、移除行尾空白、移除末尾空行
     *
     * @param actual   实际输出
     * @param expected 期望输出
     * @return 是否匹配
     */
    public boolean matches(String actual, String expected) {
        return normalize(actual).equals(normalize(expected));
    }

    /**
     * 标准化输出内容
     *
     * @param value 原始内容
     * @return 标准化后的行列表
     */
    private List<String> normalize(String value) {
        if (StrUtil.isBlank(value)) {
            return List.of();
        }
        List<String> lines = new ArrayList<>(TestCaseInputNormalizer.normalizeLineEndings(value)
                .lines()
                .map(StrUtil::trimEnd)
                .toList());
        // 移除末尾的空行
        while (!lines.isEmpty() && lines.get(lines.size() - 1).isEmpty()) {
            lines.remove(lines.size() - 1);
        }
        return lines;
    }
}
