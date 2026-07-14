package com.example.lovepoints;

import com.example.lovepoints.handler.LovePointsHandler;
import com.example.lovepoints.service.PointsService;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 应用程序主入口，启动原生 HttpServer 并配置高并发工作线程池
 */
public class Main {
    private static final int DEFAULT_PORT = 8001;

    public static void main(String[] args) {
        int port = DEFAULT_PORT;
        if (args.length > 0) {
            try {
                port = Integer.parseInt(args[0]);
            } catch (NumberFormatException e) {
                System.err.println("Invalid port number specified. Using default port: " + DEFAULT_PORT);
            }
        }

        // 初始化核心业务逻辑
        PointsService pointsService = new PointsService();

        try {
            // 创建 HttpServer 绑定至指定端口
            HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);

            // 绑定根路径，所有的路由交由 Front Controller 进行路由分发
            server.createContext("/", new LovePointsHandler(pointsService));

            // 动态配置高并发线程池以支持高吞吐并发请求
            int cpuCores = Runtime.getRuntime().availableProcessors();
            // 鉴于 HTTP 请求多为 IO/网络密集型，设置稍大线程池以提升吞吐
            int corePoolSize = Math.max(32, cpuCores * 4);
            int maxPoolSize = Math.max(128, cpuCores * 16);

            ThreadPoolExecutor executor = new ThreadPoolExecutor(
                    corePoolSize,
                    maxPoolSize,
                    60L, TimeUnit.SECONDS,
                    new LinkedBlockingQueue<>(50000), // 队列长度设为 5 万，在大并发下防止内存耗尽
                    runnable -> {
                        Thread t = new Thread(runnable);
                        t.setName("http-server-worker-" + t.getId());
                        t.setDaemon(true); // 设为守护线程，避免阻止主进程退出
                        return t;
                    },
                    new ThreadPoolExecutor.CallerRunsPolicy() // 核心背压防护：若负载极高，由调用线程执行任务，实现自我限流与防爆
            );

            server.setExecutor(executor);

            // 启动服务器
            server.start();
            System.out.println("=================================================");
            System.out.println("爱心积分系统已成功启动！");
            System.out.println("监听端口: " + port);
            System.out.println("技术底座: JDK HttpServer (无任何第三方外部框架)");
            System.out.println("并发处理: 高并发自适应线程池 (" + corePoolSize + " ~ " + maxPoolSize + " 线程)");
            System.out.println("=================================================");

            // 挂载优雅关机钩子
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                System.out.println("检测到停机信号，正在关闭服务...");
                server.stop(2); // 优雅停机，最多等待2秒让现有请求完成
                executor.shutdown();
                pointsService.shutdown();
                System.out.println("服务已安全退出。");
            }, "shutdown-hook-thread"));

        } catch (IOException e) {
            System.err.println("Failed to start HTTP server on port " + port + ": " + e.getMessage());
            e.printStackTrace();
            System.exit(1);
        }
    }
}
