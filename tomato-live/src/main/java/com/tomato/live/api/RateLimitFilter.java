package com.tomato.live.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class RateLimitFilter extends OncePerRequestFilter {
    private final StringRedisTemplate redis;
    private final JwtDecoder jwtDecoder;
    private final boolean enabled;
    private final int orders;
    private final int location;
    private final int support;
    private final int eval;
    private final int webhook;
    public RateLimitFilter(StringRedisTemplate redis, JwtDecoder jwtDecoder,
            @Value("${rate-limit.enabled:true}") boolean enabled,
            @Value("${rate-limit.orders-per-minute:30}") int orders,
            @Value("${rate-limit.location-per-minute:30}") int location,
            @Value("${rate-limit.support-per-minute:20}") int support,
            @Value("${rate-limit.eval-per-minute:10}") int eval,
            @Value("${rate-limit.webhook-per-minute:300}") int webhook) {
        this.redis=redis; this.jwtDecoder=jwtDecoder; this.enabled=enabled; this.orders=orders; this.location=location;
        this.support=support; this.eval=eval; this.webhook=webhook;
    }
    @Override protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String path=req.getRequestURI(); String method=req.getMethod(); int limit=0; String bucket=null;
        if ("POST".equals(method) && "/api/orders".equals(path)) {limit=orders;bucket="orders";}
        else if ("POST".equals(method) && path.matches("/api/riders/[^/]+/location")) {limit=location;bucket="location";}
        else if ("POST".equals(method) && "/api/support/ask".equals(path)) {limit=support;bucket="support";}
        else if ("POST".equals(method) && ("/api/eval/actors".equals(path) || path.matches("/api/auth/.*"))) {limit=eval;bucket="eval";}
        else if ("POST".equals(method) && "/api/payments/webhook".equals(path)) {limit=webhook;bucket="webhook";}
        if (!enabled || bucket==null) { chain.doFilter(req,res); return; }
        String actor=req.getRemoteAddr();
        String authorization=req.getHeader("Authorization");
        if (authorization!=null && authorization.startsWith("Bearer ")) {
            try { actor=jwtDecoder.decode(authorization.substring(7)).getSubject(); }
            catch (RuntimeException ignored) { /* Security returns the standard 401 response. */ }
        }
        String key="rate:"+bucket+":"+actor+":"+(System.currentTimeMillis()/60000);
        Long count=redis.opsForValue().increment(key);
        if (count!=null && count==1) redis.expire(key, Duration.ofMinutes(2));
        if (count!=null && count>limit) {
            res.setStatus(HttpStatus.TOO_MANY_REQUESTS.value()); res.setContentType("application/json");
            res.setHeader("Retry-After", Long.toString(60-(System.currentTimeMillis()/1000%60)));
            String requestId=java.util.UUID.randomUUID().toString(); res.setHeader("X-Request-Id",requestId);
            res.getWriter().write("{\"error\":{\"code\":\"RATE_LIMITED\",\"message\":\"Request limit exceeded; retry after the indicated delay\",\"request_id\":\""+requestId+"\"}}"); return;
        }
        chain.doFilter(req,res);
    }
}
