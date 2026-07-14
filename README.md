# 患者向科室捐赠爱心积分系统

本系统是一个基于 **JDK 原生 HttpServer** 实现的轻量级、超高并发 HTTP 后端服务。它符合“禁止使用任何第三方外部框架”的严格作业规定，除单元测试使用 JUnit 外，未引入任何第三方依赖。

---

## 🚀 核心设计思路与高并发解决方案

1. **Front Controller 设计模式**
   - 通过将原生 `HttpServer` 上下文绑定到根目录 `/`，并在 `LovePointsHandler` 内部使用预编译好的正则表达式对请求进行精准路由和分发。这种设计能够优雅地实现像 RESTful 路径参数（如 `/{患者ID}/session`、`/{科室ID}/donate`、`/{科室ID}/topdonors`）的匹配和安全校验。
   
2. **高并发与防挂起线程模型**
   - 默认的原生 `HttpServer` 是单线程同步执行的，并发能力极低。
   - 本项目通过为 `HttpServer` 配置自适应的 `ThreadPoolExecutor`。设置合理的核心与最大线程数（自适应 CPU 核心数），并配置 `LinkedBlockingQueue` 缓冲队列以及 `CallerRunsPolicy` 饱和拒绝策略（作为背压降级防护，防止大流量下内存溢出/OOM，保障系统长期稳定且不崩溃）。

3. **时序安全防护（提前拦截）**
   - 在 POST `/{科室ID}/donate` 请求进入时，第一步通过 `sessionkey` 进行合法性校验。
   - 若校验失败（会话非法或过期），**立即**返回 `403 Forbidden` 阻断，拒绝读取及反序列化 HTTP Request Body 字节流。这彻底消除了大 Body 垃圾流量非法消耗 IO 及 CPU 资源的隐患。

4. **TOP-K 算法升级：O(n log 20) 最小堆**
   - 废弃了每次查询都对整个科室进行全量排序的 O(n log n) 传统做法。
   - 引入 Java 原生 `PriorityQueue` 维护大小为 20 的最小堆（最弱的患者排在堆顶，积分较小或积分相同且患者 ID 较大）。
   - 遍历科室所有捐赠数据时，直接与堆顶进行强弱对比，实现仅需 **O(n log 20)** 复杂度即可完成 TOP 20 排行榜提取，极大减轻了读请求对 CPU 的开销。

5. **并发安全且极速的数据结构**
   - **会话管理**：利用双向 `ConcurrentHashMap`（`patientSessions` 与 `tokenSessions`）。通过读写分离的快速通道，避免不必要的锁争用；在需要创建或销毁过期 Token 时利用 `compute` 维持原子性。
   - **过期会话清理**：挂载单线程守护定时器（每分钟运行），自动扫描并清理过期的 Token，规避长期运行产生的内存泄露。
   - **积分捐赠数据**：采用双层嵌套的并发容器 `ConcurrentHashMap<Integer, ConcurrentHashMap<Integer, Integer>>` 存储“科室 -> 患者 -> 最高积分”。当同一患者对同一科室多次捐赠时，通过 `merge(patientId, points, Math::max)` 无锁且线程安全地保存最高积分，满足独立记录保存和高效去重排序的双重需求。

---

## 🛠 编译与运行说明

### 1. 编译打包 (产生可执行 JAR)
在项目根目录下（即包含 `pom.xml` 的目录），打开命令行并执行以下 Maven 命令：
```bash
mvn clean package
```
**构建一致性保障**：本项目已在 `pom.xml` 中配置好自动化构建流程，执行 `mvn package` 时，最新的可运行包会自动输出到项目根目录下，命名为 **`love-points-system.jar`**，保证“源码与根目录 JAR 一致”。

### 2. 启动服务
您可以通过以下命令运行此服务（默认监听 `8001` 端口）：
```bash
java -jar love-points-system.jar
```
如果您想要指定其他端口运行（例如 `8002`），可在启动命令后直接追加端口参数：
```bash
java -jar love-points-system.jar 8002
```

---

## 🔗 核心 API 规范

### 1. 获取患者会话
- **请求方法**：`GET`
- **URL**：`http://localhost:8001/1234/session`
- **响应**：会话密钥（例如 `QwER12A`），有效期为 10 分钟。10 分钟内重复获取将返回相同值。

### 2. 提交爱心积分
- **请求方法**：`POST`
- **URL**：`http://localhost:8001/888/donate?sessionkey=QwER12A`
- **请求体**：整型积分数值（例如 `50`）
- **响应**：状态码 `200`，空响应体。如果会话非法或过期，返回 `403 Forbidden`。

### 3. 查询科室爱心积分贡献榜
- **请求方法**：`GET`
- **URL**：`http://localhost:8001/888/topdonors`
- **响应**：CSV 格式的字符串（例如 `1234=50,5678=30`），按积分降序排序，仅显示前 20 条，同一患者仅保留在此科室捐赠的最高积分。
