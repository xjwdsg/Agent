package io.github.xjwdsg.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * CacheService L1 缓存单元测试。
 * 覆盖：写入命中、未命中、覆盖、并发读写不抛异常（P1-16③ synchronizedMap 回归）。
 * 只使用无参构造器（L1 为纯内存结构），不触碰 L2 的 Redis/Qdrant。
 */
class CacheServiceTest {

    private CacheService cacheService;

    @BeforeEach
    void setUp() {
        cacheService = new CacheService();
    }

    @Test
    void putAndGet_shouldHit() {
        cacheService.addToL1Cache("question1", "answer1");
        assertEquals("answer1", cacheService.searchInL1Cache("question1"));
    }

    @Test
    void getMiss_shouldReturnNull() {
        assertNull(cacheService.searchInL1Cache("not-exists"));
    }

    @Test
    void overwrite_shouldReturnLatest() {
        cacheService.addToL1Cache("q", "v1");
        cacheService.addToL1Cache("q", "v2");
        assertEquals("v2", cacheService.searchInL1Cache("q"));
    }

    @Test
    void concurrentReadWrite_shouldNotThrow() throws Exception {
        int threads = 8;
        int iterations = 200;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            final int seed = t;
            futures.add(pool.submit(() -> {
                try {
                    start.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                for (int i = 0; i < iterations; i++) {
                    String key = "k-" + seed + "-" + i;
                    cacheService.addToL1Cache(key, "v");
                    cacheService.searchInL1Cache(key);
                }
            }));
        }
        start.countDown();
        for (Future<?> f : futures) {
            f.get(30, TimeUnit.SECONDS);   // 若有 ConcurrentModificationException 会在此抛
        }
        pool.shutdown();
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
    }
}