package com.superstar.web.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.superstar.web.entity.AppUser;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface AppUserMapper extends BaseMapper<AppUser> {
    /**
     * 创建任务前锁住用户行：同一用户的「统计活跃任务 + 插入新任务」在数据库层串行化，
     * 跨线程、跨 JVM 实例都有效（必须放在同一个 @Transactional / TransactionTemplate 里）。
     */
    @Select("SELECT id FROM app_user WHERE id = #{userId} FOR UPDATE")
    Long lockUserForTaskCreate(@Param("userId") Long userId);
}
