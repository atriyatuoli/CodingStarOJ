package com.example.submission.service;

import com.example.pojo.dto.CreateSubmissionDTO;
import com.example.pojo.dto.MySubmissionQueryDTO;
import com.example.pojo.vo.CreateSubmissionVO;
import com.example.pojo.vo.MySubmissionPageVO;
import com.example.pojo.vo.SubmissionVO;

import java.util.List;

public interface SubmissionService {
    CreateSubmissionVO submit(CreateSubmissionDTO request);
    SubmissionVO getSubmission(Long id);
    List<SubmissionVO> listRecent();

    /**
     * 当前登录用户自己的提交历史，服务端分页。
     *
     * <p>与 {@link #listRecent()} 不同，这里对学生和教师使用同一条“仅本人”过滤，
     * 教师身份不会放宽为全平台查询。</p>
     */
    MySubmissionPageVO listMine(MySubmissionQueryDTO query);
}
