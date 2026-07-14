package com.example.lovepoints.service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 业务服务单元测试：覆盖会话逻辑、捐赠记录最高积分更新规则，以及高并发多线程场景下的准确性
 */
public class PointsServiceTest {

    private PointsService pointsService;

    @BeforeEach
    public void setUp() {
        pointsService = new PointsService();
    }

    @AfterEach
    public void tearDown() {
        pointsService.shutdown();
    }

    @Test
    public void testSessionManagement() {
        int patientId = 1234;
        String key1 = pointsService.getOrCreateSession(patientId);
        assertNotNull(key1);
        assertFalse(key1.isEmpty());

        // 10分钟内重复获取，应返回相同的 key
        String key2 = pointsService.getOrCreateSession(patientId);
        assertEquals(key1, key2);

        // 另一个患者应返回不同的 key
        String key3 = pointsService.getOrCreateSession(5678);
        assertNotEquals(key1, key3);
    }

    @Test
    public void testDonateAndIntercept() {
        int patientId = 111;
        int deptId = 222;
        String validKey = pointsService.getOrCreateSession(patientId);

        // 使用合法的 sessionkey 捐赠
        int resultValid = pointsService.donatePoints(deptId, validKey, 100);
        assertEquals(patientId, resultValid);

        // 使用非法的 sessionkey 捐赠
        int resultInvalid = pointsService.donatePoints(deptId, "INVALID_KEY", 50);
        assertEquals(-1, resultInvalid);
    }

    @Test
    public void testTopDonorsLogic() {
        int deptId = 888;
        String key1 = pointsService.getOrCreateSession(1001);
        String key2 = pointsService.getOrCreateSession(1002);
        String key3 = pointsService.getOrCreateSession(1003);

        // 1001 捐赠多次（最高 80）
        pointsService.donatePoints(deptId, key1, 30);
        pointsService.donatePoints(deptId, key1, 80);
        pointsService.donatePoints(deptId, key1, 50);

        // 1002 捐赠多次（最高 60）
        pointsService.donatePoints(deptId, key2, 60);
        pointsService.donatePoints(deptId, key2, 40);

        // 1003 捐赠一次（最高 90）
        pointsService.donatePoints(deptId, key3, 90);

        // 排行榜结果应为 1003=90,1001=80,1002=60
        String topDonors = pointsService.getTopDonors(deptId);
        assertEquals("1003=90,1001=80,1002=60", topDonors);
    }

    @Test
    public void testConcurrentDonation() throws InterruptedException {
        int threadCount = 200;
        int deptId = 999;
        ExecutorService executor = Executors.newFixedThreadPool(32);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch endLatch = new CountDownLatch(threadCount);

        // 预生成 session keys
        String[] keys = new String[threadCount];
        for (int i = 0; i < threadCount; i++) {
            keys[i] = pointsService.getOrCreateSession(i + 1);
        }

        for (int i = 0; i < threadCount; i++) {
            final int index = i;
            final String sessionKey = keys[i];
            executor.submit(() -> {
                try {
                    startLatch.await(); // 等待发令枪响，统一触发并发
                    // 每个患者进行多次不同的捐赠
                    pointsService.donatePoints(deptId, sessionKey, (index + 1) * 2);
                    pointsService.donatePoints(deptId, sessionKey, (index + 1) * 10); // 历史最高记录
                    pointsService.donatePoints(deptId, sessionKey, (index + 1) * 5);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    endLatch.countDown();
                }
            });
        }

        startLatch.countDown(); // 发令枪响！
        assertTrue(endLatch.await(5, TimeUnit.SECONDS), "并发测试超时");
        executor.shutdown();

        // 验证 TOP 20 排行榜
        String topDonors = pointsService.getTopDonors(deptId);
        assertNotNull(topDonors);
        assertFalse(topDonors.isEmpty());

        // 解析并校验数据
        String[] records = topDonors.split(",");
        assertTrue(records.length <= 20, "榜单元素个数超过 20 个！");
        
        // 排在第一位的应该是积分最高的患者（即第200个患者，最高积分为 200 * 10 = 2000）
        assertEquals("200=2000", records[0]);
    }
}
