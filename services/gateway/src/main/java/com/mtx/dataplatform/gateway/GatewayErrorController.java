package com.mtx.dataplatform.gateway;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
// Spring Boot 4 将 ErrorController 从 org.springframework.boot.web.servlet.error
// 迁移到 org.springframework.boot.webmvc.error，此处按当前基线导入。
import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * <pre>
 * Gateway 业务入口的受控错误响应。
 * 用途：接管 Spring Boot 默认错误页，使未匹配路由、方法不匹配等失败统一返回稳定的
 *      JSON 错误码，而不是白页或包含内部细节的默认响应。
 *
 * 为什么不用 @RequestMapping("/**") 兜底控制器：
 * Spring MVC 中 @RequestMapping("/**") 会与 Gateway 注册的 RouterFunction 争抢同一批路径，
 * 一旦优先级更高就会把已登记的业务路由全部截走。因此这里只实现 ErrorController，
 * 由容器在确认没有处理器/发生错误后回调，不参与正常路由匹配。
 *
 * 1. 不记录请求体，避免把业务负载写进网关日志。
 * 2. 不暴露下游服务名、地址或内部异常细节。
 * 3. /internal/** 与 /actuator/** 之外的未知路径同样走这里，保持一致的 404 语义。
 * </pre>
 */
@RestController
public class GatewayErrorController implements ErrorController {

    private static final Logger log = LoggerFactory.getLogger(GatewayErrorController.class);

    @RequestMapping("/error")
    public ResponseEntity<Map<String, String>> handleError(HttpServletRequest request) {
        Object statusAttribute = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE);
        int statusCode = statusAttribute instanceof Integer value ? value : HttpStatus.NOT_FOUND.value();
        Object uriAttribute = request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI);
        String path = uriAttribute instanceof String value ? value : request.getRequestURI();

        // 只记录状态码与方法/路径，用于确认未开放路径确实被拒绝。
        log.info("Rejected business request: status={}, method={}, path={}",
                statusCode, request.getMethod(), path);

        if (statusCode == HttpStatus.NOT_FOUND.value()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of(
                            "code", "ROUTE_NOT_FOUND",
                            "message", "No business API route is registered for this path"
                    ));
        }
        if (statusCode >= 500) {
            // 下游不可用等网关侧失败：返回受控 5xx，不回传下游异常文本。
            return ResponseEntity.status(statusCode)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of(
                            "code", "UPSTREAM_UNAVAILABLE",
                            "message", "The upstream service is temporarily unavailable"
                    ));
        }
        return ResponseEntity.status(statusCode)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of(
                        "code", "REQUEST_REJECTED",
                        "message", "The request could not be processed by the gateway"
                ));
    }
}
