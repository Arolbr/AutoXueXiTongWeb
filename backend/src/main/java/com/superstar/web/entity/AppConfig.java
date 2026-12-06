package com.superstar.web.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("app_config")
public class AppConfig {
    @TableId(type = IdType.AUTO)
    private Long id;
    /** 配置归属：default / 账号名 */
    private String scope;
    private String content;
    private LocalDateTime updatedAt;
}
