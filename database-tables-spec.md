# 数据存储结构与并发逻辑说明 (database-tables-spec.md)

本系统遵循**“无数据持久化”**的非功能需求，所有数据均存储在 JVM 堆内存中。为了保证高并发下的线程安全和数据一致性，数据存储结构未使用关系型数据库，而是完全基于内存并发容器进行设计。

---

## 1. 内存数据模型设计

### 1.1 患者会话映射表 (patientSessions)
- **容器类型**：`ConcurrentHashMap<Integer, SessionInfo>`
- **键 (Key)**：`patientId` (Integer, 患者ID) - 唯一标识
- **值 (Value)**：`SessionInfo` 对象
  - `sessionKey` (String, 会话密钥) - 仅含大小写字母、数字，长度为 7 位
  - `expireTime` (long, 过期绝对时间戳，单位毫秒)

### 1.2 会话密钥反查表 (tokenSessions)
- **容器类型**：`ConcurrentHashMap<String, SessionInfo>`
- **键 (Key)**：`sessionKey` (String, 会话密钥) - 用于快速拦截和会话校验
- **值 (Value)**：`SessionInfo` 对象 - 映射回具体的患者 ID 及其过期时间

### 1.3 科室捐赠数据表 (departmentDonors)
- **容器类型**：`ConcurrentHashMap<Integer, ConcurrentHashMap<Integer, Integer>>`
- **外层键 (Outer Key)**：`departmentId` (Integer, 科室ID)
- **内层键 (Inner Key)**：`patientId` (Integer, 患者ID)
- **内层值 (Inner Value)**：`maxPoints` (Integer, 该患者在该科室捐赠的最高积分数值)
- **一致性保证**：同一患者多次捐赠只保留最高记录。在并发写入时，通过 `patientMap.merge(patientId, points, Math::max)` 保证无锁原子合并。

---

## 2. 垃圾回收与内存防御 (GC & TTL)
- **会话清理**：在 `PointsService` 中，通过 `ScheduledExecutorService` 启动一个周期为 1 分钟的单线程守护定时器。该定时器遍历 `patientSessions`，一旦检测到 `session.isExpired(now)` 为 true，则会同步将该 Session 从 `patientSessions` 和 `tokenSessions` 中 `remove` 掉，防止过期的会话垃圾无限堆积，确保内存资源长期平稳。
- **数据保留**：根据需求，会话过期后，对应的积分捐赠数据永久保留在 `departmentDonors` 中，不随会话清理而删除。
