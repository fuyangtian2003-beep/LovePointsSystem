# 闪光点与优秀设计藏宝阁 (goodies.md)

本文件记录本项目中优秀的高并发性能优化、架构闪光点以及可复用的技术沉淀。

1. **自适应线程池与背压机制 (ThreadPoolExecutor + CallerRunsPolicy)**
   - **设计精髓**：配置守护线程池，核心数根据 `availableProcessors()` 动态伸缩。使用 `CallerRunsPolicy` 拒绝策略，当任务队列爆满时，让 HttpServer 的分发线程直接同步执行任务，自然在入口形成“背压锁阻碍”，强制限流防 OOM。
   - **复用提示词**：
     > “在无框架的 Java HTTP 服务中，设置 ThreadPoolExecutor 核心/最大线程，配以 CallerRunsPolicy 实现天然的系统背压防护，防止突发流量冲垮服务。”

2. **读写分离与双检验的会话管理 (Double-Check Cache)**
   - **设计精髓**：在 `getOrCreateSession` 时，通过 `patientSessions.get(patientId)` 提供无锁快速读取通道。仅在会话不存在或已过期时，才进入 `compute` 的排他块。大并发下 99% 的请求可经由无锁通道瞬间返回。
   - **复用提示词**：
     > “为并发缓存设计‘读写分离双重校验（Double-Check Pattern）’，最大化减小 ConcurrentHashMap 在 compute 块中的同步竞争。”

3. **多维嵌套 ConcurrentHashMap 无锁乐观合并**
   - **设计精髓**：针对“科室-患者-最高积分”的统计需求，使用 `ConcurrentHashMap` 嵌套。更新时直接通过 `merge(patientId, points, Math::max)` 配合 CAS 机制，由底层硬件层面实现多线程下最高积分的更新，性能极高。

4. **TOP 20 排行榜 O(n log 20) 最小堆算法**
   - **设计精髓**：弃用 O(n log n) 的全量 Stream 排序，转而使用 `PriorityQueue` 维护大小为 20 的最小堆。堆顶存放 TOP 20 中“最弱”的元素。遍历时与堆顶进行快速强弱对比并做动态淘汰，让读请求的 CPU 耗费不再随患者总数膨胀而剧烈上升。
   - **复用提示词**：
     > “在大样本的 TOP-K 排名查询中，使用 PriorityQueue 最小堆实现在 O(n log K) 复杂度下的动态淘汰排序，代替全量排序以节省 CPU。”
