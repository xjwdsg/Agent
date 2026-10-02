package io.github.xjwdsg.service;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import io.qdrant.client.ConditionFactory;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.grpc.Common;
import io.qdrant.client.grpc.JsonWithInt;
import io.qdrant.client.grpc.Points;
import lombok.extern.slf4j.Slf4j;
import io.qdrant.client.grpc.Common.Filter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;


@Slf4j
@Component
public class CacheService {
//    private static final Logger log = LoggerFactory.getLogger(CacheService.class);
    //Map的Value改成
    private final Map<String,String> map;
    private final Long TTL_DAYS = 30L;
    @Autowired
    private EmbeddingModel embeddingModel;
    @Autowired
    private QdrantClient client;
    public CacheService(){
        // 线程安全 LRU：LinkedHashMap(accessOrder) 负责淘汰，外层 synchronizedMap 保证并发读写安全
        map = Collections.synchronizedMap(new LinkedHashMap<String,String>(16,0.75f,true){
              @Override
              protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > 1000;
              }
        });
    }
    public String searchInL1Cache(String query){
        return map.getOrDefault(query, null);
    }
    public boolean addToL1Cache(String query, String result){
        map.put(query,result);
        return true;
    }
    public String searchInL2Cache(String query){
        Response<Embedding> embed = embeddingModel.embed(query);
        Embedding content = embed.content();
        List<Float> floats = content.vectorAsList();
        try {
            List<Points.ScoredPoint> points = client.searchAsync(
                    Points.SearchPoints.newBuilder()
                            .setCollectionName("search")
                            .addAllVector(floats)
                            .setLimit(1)
                            .setScoreThreshold(0.90f)
                            .setWithPayload(io.qdrant.client.WithPayloadSelectorFactory.enable(true))
                            .build()
            ).get();
            if(points.size() > 0) {
                Map<String, JsonWithInt.Value> valueMap = points.get(0).getPayloadMap();
                if (!valueMap.containsKey("result")) {
                    log.warn("查询到的点没有 result 字段，抛弃该结果");
                    return null;
                }
                String value = valueMap.get("result").getStringValue();
                //TODO:这边需要设置具体的字段名字,等设置完我们再考虑
                return value;
            }
        } catch (InterruptedException e) {
            log.info("查询 L2 缓存时发生中断异常: " + e.getMessage());
            throw new RuntimeException(e);
        } catch (ExecutionException e) {
            log.info("查询 L2 缓存时发生执行异常: " + e.getMessage());
            throw new RuntimeException(e);
        }
        return null;
    }
    public boolean addToL2Cache(String query,String result){
        Response<Embedding> embed = embeddingModel.embed(query);
        List<Float> floats = embed.content().vectorAsList();

        Points.PointStruct point = Points.PointStruct.newBuilder()
                .setId(io.qdrant.client.PointIdFactory.id(java.util.UUID.randomUUID()))
                .setVectors(io.qdrant.client.VectorsFactory.vectors(floats))
                .putPayload("query", io.qdrant.client.ValueFactory.value(query))
                .putPayload("result", io.qdrant.client.ValueFactory.value(result))
                .putPayload("time", io.qdrant.client.ValueFactory.value(System.currentTimeMillis()))
                .build();
        try {
            client.upsertAsync("search", java.util.List.of(point)).get();
            return true;
        } catch (InterruptedException e) {
            log.info("添加 L2 缓存时发生中断异常: " + e.getMessage());
            return false;
        } catch (ExecutionException e) {
            log.info("添加 L2 缓存时发生执行异常: " + e.getMessage());
            return false;
        }
    }
    @Scheduled(cron = "0 0 3 * * ?")
    public void clearL2Cache(){
        log.info("开始清理过期缓存");
        deleteExpired();
    }
    private int deleteExpired(){
        long expiredTime = System.currentTimeMillis() - TTL_DAYS*24*3600000L;
        // 构造过滤条件：time < expiredTime
        Filter filter = Filter.newBuilder()
                .addMust(ConditionFactory.range("time",
                        Common.Range.newBuilder().setLt((double) expiredTime).build()))
                .build();
        try {
            var result = client.deleteAsync(
                    Points.DeletePoints.newBuilder()
                            .setCollectionName("search")
                            .setPoints(Points.PointsSelector.newBuilder()
                                    .setFilter(filter)
                                    .build())
                            .build()
            ).get();
            log.info("过期缓存清理完成，过期阈值: {}, 操作状态: {}", expiredTime, result.getStatus());
            return 0;
        } catch (InterruptedException e) {
            log.warn("清理过期缓存时发生中断异常: {}", e.getMessage());
            Thread.currentThread().interrupt();
            return -1;
        } catch (ExecutionException e) {
            log.warn("清理过期缓存时发生执行异常: {}", e.getMessage());
            return -1;
        }
    }
}
