package com.example.lovepoints.model;

/**
 * 患者会话信息实体
 */
public class SessionInfo {
    private final int patientId;
    private final String sessionKey;
    private final long expireTime; // 过期时间戳（毫秒）

    public SessionInfo(int patientId, String sessionKey, long expireTime) {
        this.patientId = patientId;
        this.sessionKey = sessionKey;
        this.expireTime = expireTime;
    }

    public int getPatientId() {
        return patientId;
    }

    public String getSessionKey() {
        return sessionKey;
    }

    public long getExpireTime() {
        return expireTime;
    }

    /**
     * 判断会话是否过期
     *
     * @param now 当前时间戳（毫秒）
     * @return true表示已过期，false表示未过期
     */
    public boolean isExpired(long now) {
        return now > expireTime;
    }
}
