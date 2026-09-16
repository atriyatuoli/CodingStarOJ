package com.example.server.service;

import com.example.pojo.dto.CreateSubmissionDTO;
import com.example.pojo.vo.CreateSubmissionVO;
import com.example.pojo.vo.SubmissionVO;

import java.util.List;

public interface SubmissionService {
    CreateSubmissionVO submit(CreateSubmissionDTO request);
    SubmissionVO getSubmission(Long id);
    List<SubmissionVO> listRecent();
}
