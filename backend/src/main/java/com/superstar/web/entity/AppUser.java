package com.superstar.web.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("app_user")
public class AppUser {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String cxUsername;      // 学习通账号
    private String cxName;          // 学习通昵称
    private String cxUid;
    private String token;
    /** 最近一次登录的设备标识：同设备复用 token，换设备才踢人 */
    private String deviceId;
    /** 人脸假摄像头视频（Y4M）的相对路径，空=走人工 */
    private String faceY4m;           // 普通会话
    private String adminToken;      // 管理员会话（与普通会话互不影响）           // 网页会话令牌
    private LocalDateTime tokenExpiresAt;
    private LocalDateTime adminTokenExpiresAt;
    private String cxCookies;       // 学习通 cookie 快照（JSON）
    private Integer quota;
    /** 1 = 管理员 */
    private Integer isAdmin;
    /** 1 = 账号被封禁（不能建任务） */
    private Integer banned;
    /** 被封禁的板块，逗号分隔：video,document,quiz,homework */
    private String banFlags;          // 可并发任务数
    private LocalDateTime createdAt;
    private LocalDateTime lastLoginAt;
}
