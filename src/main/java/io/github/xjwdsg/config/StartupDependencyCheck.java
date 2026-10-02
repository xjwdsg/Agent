package io.github.xjwdsg.config;

import io.github.xjwdsg.config.PropertyConfig.QdrantConfiguration;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.grpc.Collections.CreateCollection;
import io.qdrant.client.grpc.Collections.Distance;
import io.qdrant.client.grpc.Collections.VectorParams;
import io.qdrant.client.grpc.Collections.VectorsConfig;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Component;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 启动依赖就绪检查（正式组件，非测试代码）。
 * <p>
 * 在应用启动完成后校验关键中间件是否就绪，不满足则抛异常阻止应用正常使用：
 * <ul>
 *   <li>Redis：探测连接（只 ping，不写入任何数据键）；</li>
 *   <li>Qdrant：校验 collection 是否存在（默认严格失败；可配置为自动创建）。</li>
 * </ul>
 * 可通过配置临时关闭（开发/单元测试时不连接真实中间件）：
 * <pre>
 *   app.startup-check.enabled: true
 *   app.startup-check.auto-create-collection: false
 * </pre>
 */
@Slf4j
@Component
public class StartupDependencyCheck {

    private static final long CHECK_TIMEOUT_SECONDS = 10;

    @Autowired
    private QdrantClient qdrantClient;
    @Autowired
    private RedisTemplate<String, String> redisTemplate;
    @Autowired
    private QdrantConfiguration qdrantConfiguration;

    /** 是否启用启动依赖检查（开发/单元测试可关闭） */
    @Value("${app.startup-check.enabled:true}")
    private boolean enabled;

    /** Qdrant collection 不存在时：true=自动创建后继续；false=抛异常阻止启动（默认严格） */
    @Value("${app.startup-check.auto-create-collection:false}")
    private boolean autoCreateCollection;

    @EventListener(ApplicationReadyEvent.class)
    public void check() {
        if (!enabled) {
            log.warn("启动依赖检查已禁用（app.startup-check.enabled=false）");
            return;
        }
        checkRedis();
        checkQdrantCollection();
        log.info("启动依赖检查通过：Redis / Qdrant 均已就绪");
    }

    private void checkRedis() {
        try {
            String pong = redisTemplate.execute((RedisCallback<String>) conn -> conn.ping());
            if (pong == null) {
                throw new IllegalStateException("Redis ping 返回 null");
            }
            log.info("Redis 连接正常: {}", pong);
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Redis 未就绪，拒绝启动: " + e.getMessage(), e);
        }
    }

    private void checkQdrantCollection() {
        String collectionName = qdrantConfiguration.getCollectionName();
        try {
            boolean exists = Boolean.TRUE.equals(
                    qdrantClient.collectionExistsAsync(collectionName)
                            .get(CHECK_TIMEOUT_SECONDS, TimeUnit.SECONDS));
            if (exists) {
                log.info("Qdrant collection '{}' 就绪", collectionName);
                return;
            }
            if (autoCreateCollection) {
                log.info("Qdrant collection '{}' 不存在，按配置自动创建", collectionName);
                createCollection(collectionName);
                return;
            }
            throw new IllegalStateException(
                    "Qdrant collection '" + collectionName + "' 不存在且未配置自动创建"
                            + "（如需自动创建请设置 app.startup-check.auto-create-collection=true）");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Qdrant 健康检查被中断", e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("Qdrant 未就绪，拒绝启动: " + e.getMessage(), e);
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Qdrant 未就绪，拒绝启动: " + e.getMessage(), e);
        }
    }

    private void createCollection(String collectionName)
            throws ExecutionException, TimeoutException, InterruptedException {
        CreateCollection createCollection = CreateCollection.newBuilder()
                .setCollectionName(collectionName)
                .setVectorsConfig(
                        VectorsConfig.newBuilder().setParams(
                                VectorParams.newBuilder()
                                        .setSize(1536)
                                        .setDistance(Distance.Cosine)
                                        .build()
                        )
                ).build();
        qdrantClient.createCollectionAsync(createCollection)
                .get(CHECK_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        log.info("Qdrant collection '{}' 创建成功", collectionName);
    }
}
