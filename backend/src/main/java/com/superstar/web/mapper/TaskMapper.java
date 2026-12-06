package com.superstar.web.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.superstar.web.entity.TaskEntity;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface TaskMapper extends BaseMapper<TaskEntity> {
}
