package com.zipinfo.project.ai.model.mapper;

import com.zipinfo.project.ai.model.dto.AiStockRow;
import org.apache.ibatis.annotations.Mapper;

/** AI 비교의 매물 읽기(SQL은 mappers/ai-mapper.xml). 없으면 null. */
@Mapper
public interface AiMapper {
    AiStockRow selectStockForAi(int stockNo);
}
