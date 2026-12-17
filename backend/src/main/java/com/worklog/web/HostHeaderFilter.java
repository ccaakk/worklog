package com.worklog.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Rejects requests whose Host header is not a loopback name. The server already binds
 * 127.0.0.1 only; this keeps a browser page on another origin from reaching the API
 * through DNS rebinding. Ports are not restricted so the Vite proxy keeps working.
 */
@Component
public class HostHeaderFilter extends OncePerRequestFilter {
    static boolean isLoopbackHost(String header) {
        if (header == null) {
            return false;
        }
        String host = header.trim().toLowerCase(Locale.ROOT);
        if (host.isEmpty()) {
            return false;
        }
        String name;
        if (host.startsWith("[")) {
            int close = host.indexOf(']');
            if (close < 0) {
                return false;
            }
            name = host.substring(0, close + 1);
        } else {
            int colon = host.indexOf(':');
            name = colon >= 0 ? host.substring(0, colon) : host;
        }
        return name.equals("127.0.0.1") || name.equals("localhost") || name.equals("[::1]");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // HTTP/1.1 always carries Host; MockMvc (and HTTP/1.0) may not. Fall back to the
        // server name the container resolved for name-based virtual hosting.
        String host = request.getHeader("Host");
        if (host == null || host.isBlank()) {
            host = request.getServerName();
        }
        if (!isLoopbackHost(host)) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setCharacterEncoding("UTF-8");
            response.setContentType("application/json;charset=UTF-8");
            response.getOutputStream().write(
                    "{\"error\":\"仅允许从本机访问\"}".getBytes(StandardCharsets.UTF_8)
            );
            return;
        }
        chain.doFilter(request, response);
    }
}
