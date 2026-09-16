package com.example.pojo.vo;

import lombok.Getter;
import lombok.Setter;

import java.util.List;

@Getter
@Setter
public class SaveAiTestInputDraftVO {
    private Integer savedCount;
    private List<String> draftIds;

    public SaveAiTestInputDraftVO() {
    }

    public SaveAiTestInputDraftVO(Integer savedCount, List<String> draftIds) {
        this.savedCount = savedCount;
        this.draftIds = draftIds;
    }

}
