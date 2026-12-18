package com.worklog.config;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.RenderingHints;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.awt.image.BufferedImage;

/**
 * Best-effort Windows tray balloon (bottom-right system notification). Works even when no browser page is open.
 * Any AWT failure (headless session, no systray) is swallowed so the backend keeps running.
 */
@Component
@ConditionalOnProperty(name = "worklog.reminders.enabled", havingValue = "true", matchIfMissing = true)
public class DesktopNotifier {
    private static final Logger log = LoggerFactory.getLogger(DesktopNotifier.class);
    private static final int MAX_BODY_CHARS = 200;

    private TrayIcon trayIcon;
    private boolean attempted;

    public synchronized void notify(String title, String text) {
        if (!ensureTray()) {
            return;
        }
        try {
            String body = text == null ? "" : text;
            if (body.length() > MAX_BODY_CHARS) {
                body = body.substring(0, MAX_BODY_CHARS) + "…";
            }
            trayIcon.displayMessage(title, body, TrayIcon.MessageType.INFO);
        } catch (Throwable ex) {
            log.info("Desktop notification failed: {}", ex.toString());
        }
    }

    private boolean ensureTray() {
        if (trayIcon != null) {
            return true;
        }
        if (attempted) {
            return false;
        }
        attempted = true;
        try {
            if (!SystemTray.isSupported()) {
                log.info("Desktop notifications unavailable: system tray is not supported");
                return false;
            }
            SystemTray tray = SystemTray.getSystemTray();
            TrayIcon icon = new TrayIcon(drawIcon(), "记工提醒", null);
            icon.setImageAutoSize(true);
            tray.add(icon);
            trayIcon = icon;
            return true;
        } catch (Throwable ex) {
            log.info("Desktop notifications unavailable: {}", ex.toString());
            return false;
        }
    }

    private static Image drawIcon() {
        int size = 32;
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(new Color(0x42, 0x6b, 0x52));
            g.fillRoundRect(1, 1, size - 2, size - 2, 9, 9);
            g.setColor(new Color(0xff, 0xfd, 0xf8));
            g.setStroke(new BasicStroke(2.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.drawArc(9, 8, 14, 14, 0, 180);
            g.drawLine(9, 15, 9, 20);
            g.drawLine(23, 15, 23, 20);
            g.drawLine(7, 20, 25, 20);
            g.drawLine(16, 6, 16, 8);
            g.fillOval(14, 22, 4, 3);
        } finally {
            g.dispose();
        }
        return image;
    }

    @PreDestroy
    public synchronized void remove() {
        if (trayIcon != null) {
            try {
                SystemTray.getSystemTray().remove(trayIcon);
            } catch (Throwable ex) {
                log.debug("Failed to remove tray icon: {}", ex.toString());
            }
            trayIcon = null;
        }
    }
}
