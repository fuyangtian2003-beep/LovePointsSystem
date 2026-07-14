# 避坑指南与问题排查记录 (problem.md)

本文件用于记录在开发“患者向科室捐赠爱心积分系统”中遇到的技术难点、原生 JDK 局限以及并发调试的排障记录。

1. **原生 JDK HttpServer 默认单线程阻塞问题**
   - **问题现象**：在高并发压力测试下，服务频繁出现连接超时、TCP 重置。
   - **原因分析**：未配置 Executor 时，原生 `HttpServer` 是单线程同步分发处理请求的。
   - **解决办法**：在主类中显式配置 `ThreadPoolExecutor`，绑定守护线程池，并配置自适应核心/最大线程数与背压策略。

2. **HttpExchange 响应体长度设置陷阱**
   - **问题现象**：POST `/donate` 成功后应返回空响应体，但使用 `sendResponseHeaders(200, 0)` 时，部分 HTTP 客户端（如 curl 或特定浏览器）会挂起卡死。
   - **原因分析**：长度参数 `0` 在原生 JDK 协议栈中代表 **Chunked Transfer Encoding**（分块传输），客户端会一直等待 Chunk 结束标志。若要表示真正的“无响应体”，长度必须传入 `-1`。
   - **解决办法**：在公共响应方法中，若返回字节数组为空，则调用 `exchange.sendResponseHeaders(statusCode, -1)`。

3. **并发读写导致的数据结构脏更新**
   - **问题现象**：在大并发压测下，若在 `compute` 块内执行多个嵌套 Map 的写操作，极易产生并发死锁或脏更新。
   - **解决办法**：使用 `departmentDonors.computeIfAbsent(deptId, k -> new ConcurrentHashMap<>())` 原子获取科室 Map，然后利用 `patientMap.merge(patientId, points, Math::max)` 乐观合并最高积分，全程无显示加锁。

4. **非法 Session 未作前置时序拦截风险**
   - **问题现象**：如果逻辑为“先读取 Request Body，再校验 Sessionkey”，恶意攻击者可能发送超大的 Garbage Body 请求，在验证失败返回 403 之前，就已经大量消耗了服务器的 IO 与反序列化 CPU。
   - **解决办法**：优化路由时序，优先校验 `sessionkey` 的合法性。若无效直接阻断并返回 `403`，只有当会话验证通过，才执行 `RequestBody` 的 InputStream 读取。

5. **编译产物不同步风险**
   - **问题现象**：若把 shade 打包配置的输出路径留在默认的 `target/` 下，根目录下的 `love-points-system.jar` 与源码很容易出现版本脱节，导致打包交付审核不通过。
   - **解决办法**：在 `pom.xml` 的 `maven-shade-plugin` 中显式指定 `<outputDirectory>${project.basedir}</outputDirectory>` 以及 `<finalName>love-points-system</finalName>`，让 Maven 打包流程强行自动更新根目录下的 JAR 包。
