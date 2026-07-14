package com.example.lovepoints.handler;

import com.example.lovepoints.service.PointsService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 原生 HTTP 处理器，处理路由分发、参数校验与解析
 */
public class LovePointsHandler implements HttpHandler {

    private final PointsService pointsService;

    // 预编译路由正则，提升高并发下的路由分发性能
    private static final Pattern SESSION_PATTERN = Pattern.compile("^/([0-9]+)/session$");
    private static final Pattern DONATE_PATTERN = Pattern.compile("^/([0-9]+)/donate$");
    private static final Pattern TOP_DONORS_PATTERN = Pattern.compile("^/([0-9]+)/topdonors$");

    public LovePointsHandler(PointsService pointsService) {
        this.pointsService = pointsService;
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod().toUpperCase();

        try {
            // 1. GET /{患者ID}/session
            Matcher sessionMatcher = SESSION_PATTERN.matcher(path);
            if (sessionMatcher.matches()) {
                if (!"GET".equals(method)) {
                    sendResponse(exchange, 405, "Method Not Allowed");
                    return;
                }
                int patientId;
                try {
                    patientId = Integer.parseInt(sessionMatcher.group(1));
                } catch (NumberFormatException e) {
                    sendResponse(exchange, 400, "Invalid patient ID format");
                    return;
                }
                String sessionKey = pointsService.getOrCreateSession(patientId);
                sendResponse(exchange, 200, sessionKey);
                return;
            }

            // 2. POST /{科室ID}/donate?sessionkey={会话密钥}
            Matcher donateMatcher = DONATE_PATTERN.matcher(path);
            if (donateMatcher.matches()) {
                if (!"POST".equals(method)) {
                    sendResponse(exchange, 405, "Method Not Allowed");
                    return;
                }
                int deptId;
                try {
                    deptId = Integer.parseInt(donateMatcher.group(1));
                } catch (NumberFormatException e) {
                    sendResponse(exchange, 400, "Invalid department ID format");
                    return;
                }

                // 从 query 中提取 sessionkey
                Map<String, String> queryParams = parseQuery(exchange.getRequestURI().getQuery());
                String sessionKey = queryParams.get("sessionkey");
                if (sessionKey == null || sessionKey.trim().isEmpty()) {
                    sendResponse(exchange, 400, "Missing query parameter: sessionkey");
                    return;
                }

                // 提前校验会话有效性，非法或过期直接拦截，无需读取请求体，避免大 Body 恶意消耗 CPU 和 IO 资源
                int patientId = pointsService.getPatientIdBySession(sessionKey);
                if (patientId == -1) {
                    sendResponse(exchange, 403, "Forbidden: Invalid or expired sessionkey");
                    return;
                }

                // 读取 POST 请求体中的积分（整型）
                int points;
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(exchange.getRequestBody(), StandardCharsets.UTF_8))) {
                    String bodyLine = reader.readLine();
                    if (bodyLine == null || bodyLine.trim().isEmpty()) {
                        sendResponse(exchange, 400, "Empty request body");
                        return;
                    }
                    points = Integer.parseInt(bodyLine.trim());
                } catch (NumberFormatException e) {
                    sendResponse(exchange, 400, "Invalid points format in body");
                    return;
                }

                // 提交捐赠（已提前校验，走受信的安全通道写入）
                pointsService.donatePointsWithVerifiedPatient(deptId, patientId, points);
                sendResponse(exchange, 200, "");
                return;
            }

            // 3. GET /{科室ID}/topdonors
            Matcher topDonorsMatcher = TOP_DONORS_PATTERN.matcher(path);
            if (topDonorsMatcher.matches()) {
                if (!"GET".equals(method)) {
                    sendResponse(exchange, 405, "Method Not Allowed");
                    return;
                }
                int deptId;
                try {
                    deptId = Integer.parseInt(topDonorsMatcher.group(1));
                } catch (NumberFormatException e) {
                    sendResponse(exchange, 400, "Invalid department ID format");
                    return;
                }
                String csvResult = pointsService.getTopDonors(deptId);
                sendResponse(exchange, 200, csvResult);
                return;
            }

            // 4. 未匹配到路由，返回 404
            sendResponse(exchange, 404, "Not Found");

        } catch (Exception e) {
            // 防御性捕获一切异常，实现“可长期稳定运行、不崩溃”的非功能性要求
            e.printStackTrace();
            try {
                sendResponse(exchange, 500, "Internal Server Error");
            } catch (IOException ignored) {
            }
        }
    }

    /**
     * 发送统一的 HTTP 响应
     */
    private void sendResponse(HttpExchange exchange, int statusCode, String responseText) throws IOException {
        byte[] responseBytes = responseText.getBytes(StandardCharsets.UTF_8);
        
        // 设置 Content-Type
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        
        if (responseBytes.length == 0) {
            // 长度设为 -1 代表没有响应体内容 (例如 POST donate 返回空响应体)
            exchange.sendResponseHeaders(statusCode, -1);
        } else {
            exchange.sendResponseHeaders(statusCode, responseBytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(responseBytes);
            }
        }
    }

    /**
     * 解析 URL Query 参数为 Map 结构
     */
    private Map<String, String> parseQuery(String query) {
        Map<String, String> queryMap = new HashMap<>();
        if (query == null || query.isEmpty()) {
            return queryMap;
        }
        String[] pairs = query.split("&");
        for (String pair : pairs) {
            int idx = pair.indexOf("=");
            if (idx > 0 && idx < pair.length() - 1) {
                queryMap.put(pair.substring(0, idx), pair.substring(idx + 1));
            } else if (idx > 0) {
                queryMap.put(pair.substring(0, idx), "");
            }
        }
        return queryMap;
    }
}
