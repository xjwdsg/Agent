package io.github.xjwdsg.Mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.github.xjwdsg.dto.Skill;
import io.github.xjwdsg.dto.SkillListVO;
import io.github.xjwdsg.dto.SkillVO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * skill 元数据表 Mapper
 * 标准 CRUD 由 MyBatis-Plus BaseMapper 提供，复杂查询走 SkillMapper.xml
 */
@Mapper
public interface SkillMapper extends BaseMapper<Skill> {

    /**
     * 从 users 表取真实 userId（注意：CommonMapper.selectIdByUsername 返回的是 count(*)，不能用于取 id）
     */
    Long selectUserIdByUsername(@Param("username") String username);

    /** 列表：当前用户未删除的技能，按更新时间倒序，附带各分组文件数 */
    List<SkillVO> selectListByUserId(@Param("userId") Long userId);

    /** 列表精简：仅取 skill 表 id、name、storage_path 三列（未删除，按更新时间倒序） */
    List<SkillListVO> selectListBriefByUserId(@Param("userId") Long userId);

    /** 详情/重名校验：按 用户 + 上级文件夹 + 技能名 查询（仅未删除） */
    Skill selectByUserAndName(@Param("userId") Long userId,
                              @Param("name") String name,
                              @Param("parentPath") String parentPath);

    /** 软删除：status 0→1（仅未删除的才命中，返回受影响行数） */
    int softDeleteByUserAndName(@Param("userId") Long userId,
                                @Param("name") String name,
                                @Param("parentPath") String parentPath);

    /** 更新元数据（名称即目录名，作为唯一键不可改，storage_path 一般保持不变） */
    int updateMetaByUserAndName(@Param("userId") Long userId,
                                @Param("name") String name,
                                @Param("parentPath") String parentPath,
                                @Param("description") String description,
                                @Param("coreInstructions") String coreInstructions,
                                @Param("storagePath") String storagePath);
}
