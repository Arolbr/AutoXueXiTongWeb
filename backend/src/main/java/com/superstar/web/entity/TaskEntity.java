package com.superstar.web.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("task")
public class TaskEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String account;
    @com.fasterxml.jackson.annotation.JsonIgnore
    private String configText;
    private String status;
    private String proxy;
    private Long pid;
    private String errorCode;
    private String errorMsg;
    /** 自动重试次数（人脸类失败才自动重试） */
    private Integer retryCount;
    /** 队列优先级：越大越先跑（同值按 id 先后） */
    private Integer priority;
    /** 管理端调整队列的时间（前端据此提示"队列已调整"） */
    private java.time.LocalDateTime priorityChangedAt;
    /** 队列位置（只在查询时计算，不落库） */
    @com.baomidou.mybatisplus.annotation.TableField(exist = false)
    private Integer queuePos;
    private LocalDateTime createdAt;
    private LocalDateTime finishedAt;
}
