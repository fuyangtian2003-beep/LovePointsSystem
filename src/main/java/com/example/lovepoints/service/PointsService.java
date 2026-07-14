package com.example.lovepoints.service;

import com.example.lovepoints.model.SessionInfo;

import java.security.SecureRandom;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * 核心业务服务，负责会话管理、积分捐赠以及排行榜统计
 */
public class PointsService {
    // 字符池，用于生成大小写字母和数字的会话密钥
    private static final String CHAR_POOL = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final long SESSION_DURATION_MS = 10 * 60 * 1000L; // 10分钟有效期

    // 会话管理器：患者ID -> 会话信息
    private final ConcurrentHashMap<Integer, SessionInfo> patientSessions = new ConcurrentHashMap<>();
    // 会话反查器：会话密钥 -> 会话信息（快速校验）
    private final ConcurrentHashMap<String, SessionInfo> tokenSessions = new ConcurrentHashMap<>();

    // 捐赠数据中心：科室ID -> (患者ID -> 该患者在该科室的最高积分)
    private final ConcurrentHashMap<Integer, ConcurrentHashMap<Integer, Integer>> departmentDonors = new ConcurrentHashMap<>();
    
    // 原始流水队列：保存每次独立捐赠的流水记录（满足“独立记录保存”的非功能性审计需求）
    private final ConcurrentLinkedQueue<String> donationLogs = new ConcurrentLinkedQueue<>();

    // 后台清理过期 Session 的定时器，防止内存泄漏
    private final ScheduledExecutorService cleanupScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "session-cleanup-task");
        t.setDaemon(true);
        return t;
    });

    public PointsService() {
        // 每分钟执行一次清理
        cleanupScheduler.scheduleAtFixedRate(this::cleanupExpiredSessions, 1, 1, TimeUnit.MINUTES);
    }

    /**
     * 获取或创建患者会话
     */
    public String getOrCreateSession(int patientId) {
        long now = System.currentTimeMillis();
        // 快速读取通道：如果已有且未过期，直接返回，避免写锁和 compute 块竞争
        SessionInfo existing = patientSessions.get(patientId);
        if (existing != null && !existing.isExpired(now)) {
            return existing.getSessionKey();
        }

        // 慢速写入/更新通道：高并发下原子性创建或更新过期会话
        SessionInfo session = patientSessions.compute(patientId, (id, cur) -> {
            if (cur != null && !cur.isExpired(now)) {
                return cur;
            }
            if (cur != null) {
                tokenSessions.remove(cur.getSessionKey());
            }
            String newKey = generateSessionKey(7); // 生成 7 位随机密钥（例如 QwER12A）
            long expireTime = now + SESSION_DURATION_MS;
            SessionInfo newSession = new SessionInfo(patientId, newKey, expireTime);
            tokenSessions.put(newKey, newSession);
            return newSession;
        });

        return session.getSessionKey();
    }

    /**
     * 根据会话密钥获取患者ID（在读取请求体前进行前置校验拦截）
     *
     * @param sessionKey 会话密钥
     * @return 患者ID；如果会话非法或已过期，则返回 -1
     */
    public int getPatientIdBySession(String sessionKey) {
        long now = System.currentTimeMillis();
        SessionInfo session = tokenSessions.get(sessionKey);
        if (session == null || session.isExpired(now)) {
            return -1;
        }
        return session.getPatientId();
    }

    /**
     * 提交捐赠积分（已通过会话校验后的安全通道）
     *
     * @param departmentId 科室ID
     * @param patientId    已校验通过的患者ID
     * @param points       爱心积分
     */
    public void donatePointsWithVerifiedPatient(int departmentId, int patientId, int points) {
        long now = System.currentTimeMillis();
        donationLogs.add("Patient[" + patientId + "] donated " + points + " to Dept[" + departmentId + "] at timestamp " + now);
        ConcurrentHashMap<Integer, Integer> patientMap = departmentDonors.computeIfAbsent(departmentId, k -> new ConcurrentHashMap<>());
        patientMap.merge(patientId, points, Math::max);
    }

    /**
     * 提交捐赠积分
     *
     * @param departmentId 科室ID
     * @param sessionKey   会话密钥
     * @param points       爱心积分
     * @return 捐赠成功返回对应的患者ID；若会话非法/过期，则返回 -1（表示被拦截）
     */
    public int donatePoints(int departmentId, String sessionKey, int points) {
        long now = System.currentTimeMillis();
        SessionInfo session = tokenSessions.get(sessionKey);
        
        // 拦截非法或过期会话
        if (session == null || session.isExpired(now)) {
            return -1;
        }

        int patientId = session.getPatientId();

        // 1. 独立流水保存（符合每次提交均为独立记录保存）
        donationLogs.add("Patient[" + patientId + "] donated " + points + " to Dept[" + departmentId + "] at timestamp " + now);

        // 2. 更新排行榜统计数据（原子 merge，高并发无锁，相同患者只保留最高积分）
        ConcurrentHashMap<Integer, Integer> patientMap = departmentDonors.computeIfAbsent(departmentId, k -> new ConcurrentHashMap<>());
        patientMap.merge(patientId, points, Math::max);

        return patientId;
    }

    /**
     * 查询科室爱心积分贡献榜（TOP 20）
     */
    public String getTopDonors(int departmentId) {
        ConcurrentHashMap<Integer, Integer> patientMap = departmentDonors.get(departmentId);
        if (patientMap == null || patientMap.isEmpty()) {
            return "";
        }

        // 使用大小为 20 的最小堆（PriorityQueue）维护 TOP 20 排行榜，避免大样本下的全量 O(n log n) 排序
        // 堆顶为当前 TOP 20 中“最弱”的元素（积分最小；积分相同时患者ID最大）
        java.util.PriorityQueue<Map.Entry<Integer, Integer>> minHeap = new java.util.PriorityQueue<>(20, (e1, e2) -> {
            int cmp = Integer.compare(e1.getValue(), e2.getValue());
            if (cmp != 0) {
                return cmp;
            }
            return Integer.compare(e2.getKey(), e1.getKey()); // 积分相同时，患者ID大的排在堆顶，优先被淘汰
        });

        // 弱一致性遍历，时间复杂度 O(n log 20)
        for (Map.Entry<Integer, Integer> entry : patientMap.entrySet()) {
            if (minHeap.size() < 20) {
                minHeap.offer(entry);
            } else {
                Map.Entry<Integer, Integer> head = minHeap.peek();
                if (head != null) {
                    // 如果当前记录比堆顶（最弱记录）强（积分更大，或者积分相同但患者ID更小），则替换
                    if (entry.getValue() > head.getValue() ||
                            (entry.getValue().equals(head.getValue()) && entry.getKey() < head.getKey())) {
                        minHeap.poll();
                        minHeap.offer(entry);
                    }
                }
            }
        }

        // 最小堆吐出的顺序是从最弱到最强，因此我们使用链表头插法（addFirst）逆序组装成从最强到最弱的顺序
        java.util.LinkedList<Map.Entry<Integer, Integer>> sortedList = new java.util.LinkedList<>();
        while (!minHeap.isEmpty()) {
            sortedList.addFirst(minHeap.poll());
        }

        return sortedList.stream()
                .map(e -> e.getKey() + "=" + e.getValue())
                .collect(Collectors.joining(","));
    }

    /**
     * 强制释放定时器资源（主要用于测试销毁）
     */
    public void shutdown() {
        cleanupScheduler.shutdown();
    }

    /**
     * 定时任务：清理过期的会话，防止内存随着时间积累而泄露
     */
    private void cleanupExpiredSessions() {
        long now = System.currentTimeMillis();
        patientSessions.entrySet().removeIf(entry -> {
            SessionInfo session = entry.getValue();
            if (session.isExpired(now)) {
                tokenSessions.remove(session.getSessionKey());
                return true;
            }
            return false;
        });
    }

    /**
     * 生成随机字母数字密钥
     */
    private String generateSessionKey(int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(CHAR_POOL.charAt(RANDOM.nextInt(CHAR_POOL.length())));
        }
        return sb.toString();
    }
}
