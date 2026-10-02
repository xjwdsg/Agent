package io.github.xjwdsg.Mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.github.xjwdsg.dto.SkillFile;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * skill_file 文件清单表 Mapper
 */
@Mapper
public interface SkillFileMapper extends BaseMapper<SkillFile> {

    /** 某个技能的全部文件清单 */
    List<SkillFile> selectListBySkillId(@Param("skillId") Long skillId);

    /** 某用户全部未删除技能的文件清单（目录树展开到文件级用，避免逐技能 N+1 查询） */
    List<SkillFile> selectByUserId(@Param("userId") Long userId);

    /** 删除某技能的全部文件清单（更新时先删后插） */
    int deleteBySkillId(@Param("skillId") Long skillId);

    /** 批量插入文件清单 */
    int insertBatch(@Param("list") List<SkillFile> list);
}
