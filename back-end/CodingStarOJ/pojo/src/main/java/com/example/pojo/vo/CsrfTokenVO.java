package com.example.pojo.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.ToString;

@Data
@AllArgsConstructor
public class CsrfTokenVO {
    private String headerName;
    @ToString.Exclude
    private String token;
}
