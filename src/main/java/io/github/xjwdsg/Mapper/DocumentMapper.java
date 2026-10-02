package io.github.xjwdsg.Mapper;

import io.github.xjwdsg.dto.Document;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface DocumentMapper {
    int insertDocument(@Param("userId") Integer userId, @Param("documentId") Long documentId, @Param("fileName") String fileName);

    Long selectMaxDocumentIdByUserId(int id);

    List<Document> selectDocumentByUserId(int id);

    int deleteDocumentByUserIdAndDocumentId(@Param("userId") Integer userId, @Param("documentId") Long documentId);
}
